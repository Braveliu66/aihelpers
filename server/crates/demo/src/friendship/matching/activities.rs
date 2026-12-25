use super::{strings, text};
use chrono::{Datelike, NaiveDate, NaiveDateTime, Timelike};
use serde_json::Value;

// 一周 21 个时间格，固定日期也保留实际日期，避免不同周的同一星期误配。
#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
struct Slot {
    weekday: u8,
    date: Option<NaiveDate>,
}

impl Slot {
    fn parse(raw: &str, local: NaiveDateTime) -> Option<Self> {
        let (day, period) = raw.split_once(':')?;
        let part = match period {
            "morning" => 0,
            "afternoon" => 1,
            "evening" => 2,
            _ => return None,
        };
        let (day, date) = if let Ok(num) = day.parse::<u8>() {
            if !(1..=7).contains(&num) {
                return None;
            }
            (num - 1, None)
        } else {
            let d = NaiveDate::parse_from_str(day, "%Y-%m-%d").ok()?;
            if d < local.date() || (d == local.date() && local.hour() >= [12, 18, 24][part]) {
                return None;
            }
            (d.weekday().num_days_from_monday() as u8, Some(d))
        };
        Some(Self {
            weekday: day * 3 + part as u8,
            date,
        })
    }

    fn label(&self) -> String {
        let day = self.date.map(|d| d.to_string()).unwrap_or_else(|| {
            ["周一", "周二", "周三", "周四", "周五", "周六", "周日"][self.weekday as usize / 3]
                .to_owned()
        });
        format!(
            "{day}{}",
            ["上午", "下午", "晚上"][self.weekday as usize % 3]
        )
    }
}

pub(super) struct Activity<'a> {
    pub id: &'a str,
    pub name: &'a str,
    slots: Vec<Slot>,
    flexible: bool,
    pub goal: &'a str,
    pub level: u8,
    pub desired: u8,
    pub frequency: u8,
    pub long_term: bool,
}

impl<'a> Activity<'a> {
    pub fn new(data: &'a Value, config: &'a Value, local: NaiveDateTime) -> Option<Self> {
        let id = text(&data["id"]);
        let catalog = config["activities"]
            .as_array()?
            .iter()
            .find(|item| item["id"] == id)?;
        let flexible = strings(&data["slots"]).any(|s| s == "any");
        let mut slots: Vec<_> = strings(&data["slots"])
            .filter_map(|s| Slot::parse(s, local))
            .collect();
        slots.sort_unstable();
        slots.dedup();
        if !flexible && slots.is_empty() {
            return None;
        }
        let field = |key: &str| data[key].as_u64().unwrap_or_default() as u8;
        Some(Self {
            id,
            name: text(&catalog["name"]),
            slots,
            flexible,
            goal: text(&data["goal"]),
            level: field("level"),
            desired: field("desiredLevel"),
            frequency: field("frequency"),
            long_term: data["longTerm"] == true,
        })
    }

    pub fn index_slots(&self) -> impl Iterator<Item = u8> + '_ {
        let flexible = if self.flexible { 21 } else { 0 };
        (0..flexible).chain(self.slots.iter().map(|s| s.weekday))
    }

    fn overlap<'b>(&'b self, b: &'b Self) -> impl Iterator<Item = Slot> + 'b {
        self.slots.iter().flat_map(move |s| {
            b.slots.iter().filter_map(move |t| {
                if s.weekday != t.weekday
                    || (s.date.is_some() && t.date.is_some() && s.date != t.date)
                {
                    None
                } else {
                    Some(*s.max(t))
                }
            })
        })
    }

    pub fn time_score(&self, b: &Self) -> Option<u32> {
        if self.flexible || b.flexible {
            return Some(100);
        }
        let common = self.overlap(b).count();
        let shorter = self.slots.len().min(b.slots.len());
        (common > 0).then(|| (100 * common.min(shorter) / shorter) as u32)
    }

    pub fn when(&self, b: &Self) -> String {
        let mut common = match (self.flexible, b.flexible) {
            (true, true) => return "双方时间灵活".to_string(),
            (true, false) => b.slots.clone(),
            (false, true) => self.slots.clone(),
            _ => self.overlap(b).collect(),
        };
        common.sort_unstable();
        common.dedup();
        common
            .iter()
            .map(Slot::label)
            .collect::<Vec<_>>()
            .join("、")
    }
}
