use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::{
    collections::VecDeque,
    io::{self, Read, Seek, SeekFrom, Write},
};

pub(super) const STEP: u64 = 15;
const SLOTS: u64 = 7 * 86400 / STEP;
// 顺序同时用于内存聚合与 samples-v1.bin，变更布局时须更换版本。
const NAMES: [&str; 11] = [
    "host_cpu",
    "host_memory",
    "rx_bps",
    "tx_bps",
    "read_bps",
    "write_bps",
    "docker_cpu",
    "docker_memory",
    "api_cpu",
    "api_memory",
    "pool_used",
];
pub(super) type Values = [Option<f64>; NAMES.len()];
const WIDTH: usize = (NAMES.len() + 1) * 8;

#[derive(Clone, Copy, Default, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub(super) enum Range {
    #[default]
    Live,
    Day,
    Week,
}

impl Range {
    pub fn step(self) -> u64 {
        match self {
            Self::Live => STEP,
            Self::Day => 300,
            Self::Week => 3600,
        }
    }
    fn size(self) -> u64 {
        match self {
            Self::Live => 40,
            Self::Day => 288,
            Self::Week => 168,
        }
    }
    fn align(self, now: u64) -> u64 {
        now / self.step() * self.step()
    }
    fn start(self, now: u64) -> u64 {
        self.align(now)
            .saturating_sub((self.size() - 1) * self.step())
    }
}

#[derive(Default)]
struct Bucket {
    at: u64,
    // 每列独立计数。缺测不能摊低均值，周趋势直接聚合原始点。
    sums: [(f64, u32); NAMES.len()],
}

#[derive(Default)]
pub(super) struct History([VecDeque<Bucket>; 3]);

impl History {
    pub fn record(&mut self, now: u64, values: Values) -> bool {
        // 快速重启可能仍在上一个槽内。保留已写入的样本，避免一格被重复加权。
        if self.0[Range::Live as usize]
            .back()
            .is_some_and(|b| b.at == Range::Live.align(now))
        {
            return false;
        }
        for range in [Range::Live, Range::Day, Range::Week] {
            let rows = &mut self.0[range as usize];
            let at = range.align(now);
            while rows.front().is_some_and(|b| b.at < range.start(now)) {
                rows.pop_front();
            }
            // 系统时间回拨时丢弃未来点。
            while rows.back().is_some_and(|b| b.at > at) {
                rows.pop_back();
            }
            if rows.back().is_none_or(|b| b.at != at) {
                rows.push_back(Bucket {
                    at,
                    ..Default::default()
                });
            }
            for ((sum, count), value) in rows.back_mut().unwrap().sums.iter_mut().zip(values) {
                if let Some(v) = value {
                    *sum += v;
                    *count += 1;
                }
            }
        }
        true
    }

    pub fn points(&self, range: Range, now: u64) -> Vec<Value> {
        self.0[range as usize]
            .iter()
            .filter(|b| b.at >= range.start(now) && b.at <= now)
            .map(|b| {
                let mut v = json!({"at":b.at});
                for (name, (sum, n)) in NAMES.iter().zip(b.sums) {
                    v[*name] = json!((n > 0).then(|| sum / f64::from(n)));
                }
                v
            })
            .collect()
    }

    pub fn restore(file: &mut (impl Read + Seek), now: u64) -> io::Result<Self> {
        let mut history = Self::default();
        file.rewind()?;
        let mut bytes = Vec::new();
        file.take(SLOTS * WIDTH as u64).read_to_end(&mut bytes)?;
        // 按采样时间而非物理偏移回放。周环回卷后，旧日期及未写入的槽不参与。
        let end = now / STEP;
        for tick in end.saturating_sub(SLOTS - 1).max(1)..=end {
            let offset = (tick % SLOTS) as usize * WIDTH;
            let Some(row) = bytes.get(offset..offset + WIDTH) else {
                continue;
            };
            let words = row.as_chunks::<8>().0;
            let at = u64::from_le_bytes(words[0]);
            if at != tick * STEP {
                continue;
            }
            let values = std::array::from_fn(|i| {
                let v = f64::from_le_bytes(words[i + 1]);
                (v.is_finite() && v >= 0.).then_some(v)
            });
            history.record(at, values);
        }
        Ok(history)
    }
}

// 每次覆盖一个 96 字节槽。时间戳和数值均为小端，NaN 表示缺测。
pub(super) fn write_sample(
    file: &mut (impl Write + Seek),
    now: u64,
    values: Values,
) -> io::Result<()> {
    let mut row = [0u8; WIDTH];
    row[..8].copy_from_slice(&Range::Live.align(now).to_le_bytes());
    for (field, v) in row[8..].as_chunks_mut::<8>().0.iter_mut().zip(values) {
        field.copy_from_slice(&v.unwrap_or(f64::NAN).to_le_bytes());
    }
    file.seek(SeekFrom::Start((now / STEP % SLOTS) * WIDTH as u64))?;
    file.write_all(&row)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    #[test]
    fn averages_ignore_missing_values_and_leave_time_gaps() {
        let mut history = History::default();
        for (at, cpu, mem) in [
            (3600, Some(10.), Some(60.)),
            (3615, None, Some(30.)),
            (3630, Some(20.), None),
            (4200, Some(60.), None),
        ] {
            let mut values = [None; 11];
            values[0] = cpu;
            values[1] = mem;
            history.record(at, values);
        }
        let day = history.points(Range::Day, 4200);
        assert_eq!(day.len(), 2);
        assert_eq!(day[0]["host_cpu"], 15.);
        assert_eq!(day[0]["host_memory"], 45.);
        assert_eq!(day[1]["at"], 4200);
        assert!(day[1]["host_memory"].is_null());
        assert_eq!(history.points(Range::Week, 4200)[0]["host_cpu"], 30.);
        assert!(history.points(Range::Live, 4800).is_empty());
    }

    #[test]
    fn ring_wrap_restart_and_expiration_keep_only_the_allowed_window() {
        let mut disk = Cursor::new(Vec::new());
        let mut data = History::default();
        for n in 1..=SLOTS + 2 {
            let row = [Some(n as f64); 11];
            write_sample(&mut disk, n * STEP, row).unwrap();
            data.record(n * STEP, row);
        }
        assert_eq!(disk.get_ref().len(), 3_870_720);
        let now = (SLOTS + 2) * STEP;
        let loaded = History::restore(&mut disk, now).unwrap();
        assert!(!data.record(now + 3, [Some(1.); 11]));
        for (range, count) in [(Range::Live, 40), (Range::Day, 288), (Range::Week, 168)] {
            let rows = loaded.points(range, now);
            assert_eq!(rows.len(), count);
            assert_eq!(rows, data.points(range, now));
            assert!(loaded.points(range, now + 7 * 86400).is_empty());
        }
    }
}
