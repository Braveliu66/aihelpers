use chrono::{DateTime, NaiveDateTime, TimeDelta};
use serde_json::Value;
use std::collections::{BTreeMap, HashMap, HashSet};
mod activities;
mod graph;
mod scoring;
use activities::Activity;
use scoring::{Rules, assess};

pub(super) struct Candidate {
    pub account: i64,
    pub gender: String,
    pub data: Value,
}

fn text(value: &Value) -> &str {
    value.as_str().unwrap_or_default()
}
fn strings(value: &Value) -> impl Iterator<Item = &str> {
    value
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(Value::as_str)
}
fn tags(value: &Value) -> Vec<&str> {
    let mut out = strings(value).collect::<Vec<_>>();
    out.sort_unstable();
    out.dedup();
    out
}

struct Person<'a> {
    account: i64,
    limit: u8,
    gender: &'a str,
    target: &'a str,
    mode: &'a str,
    relaxed: bool,
    answers: Vec<Option<(u8, bool)>>,
    missed: u64,
    interests: Vec<&'a str>,
    show_interests: bool,
    values: Vec<&'a str>,
    communication: Vec<&'a str>,
    preference: Vec<&'a str>,
    ai_interests: Vec<&'a str>,
    goals: Vec<&'a str>,
    pace: Vec<&'a str>,
    sources: &'a Value,
    activities: Vec<Activity<'a>>,
}

impl<'a> Person<'a> {
    fn new(
        c: &'a Candidate,
        config: &'a Value,
        rules: &Rules,
        local: NaiveDateTime,
    ) -> Option<Self> {
        let d = &c.data;
        let mode = text(&d["mode"]);
        let target = text(&d["targetGender"]);
        if !matches!(mode, "friendship" | "partner" | "combined")
            || !matches!(target, "male" | "female" | "any")
            || !matches!(c.gender.as_str(), "male" | "female")
        {
            return None;
        }
        let p = &d["portrait"];
        let f = &p["friendship"];
        let b = &p["partner"];
        let answers = rules
            .questions
            .iter()
            .map(|&(id, _, _)| {
                d["answers"][id].as_u64().filter(|&x| x <= 2).map(|x| {
                    (
                        x as u8,
                        rules.v2 && strings(&d["important"]).any(|k| k == id),
                    )
                })
            })
            .collect();
        let activities = d["activities"]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(|item| Activity::new(item, config, local))
            .collect();
        Some(Self {
            account: c.account,
            missed: d["emptyRounds"].as_u64().unwrap_or_default(),
            limit: if d["request"]["confirmThree"] == true {
                3
            } else {
                1
            },
            gender: c.gender.as_str(),
            target,
            mode,
            relaxed: d["allowLowerScore"] == true,
            answers,
            interests: tags(&d["profile"]["interests"]),
            show_interests: d["profile"]["showInterests"] == true,
            values: tags(&f["values"]),
            communication: tags(&f["communication"]),
            preference: tags(&f["socialPreference"]),
            ai_interests: tags(&p["interests"]),
            goals: tags(&b["activityGoals"]),
            pace: tags(&b["pace"]),
            sources: &p["sourceCategories"],
            activities,
        })
    }

    // 按意愿、性别、活动、周时段缩小候选范围，具体日期交集在评分时再次核实。
    fn keys(&self, combined: bool) -> Vec<(&str, u8)> {
        let mut keys = vec![];
        if !combined && self.mode != "partner" {
            keys.push(("", 0));
        }
        if self.mode != "friendship" {
            for a in &self.activities {
                keys.extend(a.index_slots().map(|s| (a.id, s)));
            }
        }
        keys
    }
}

pub(super) fn allocate(
    users: &[Candidate],
    excluded: &HashSet<(i64, i64)>,
    config: &Value,
    reveal_ms: i64,
) -> Vec<(i64, i64, Value)> {
    #[cfg(test)]
    tests::CANDIDATES.set(0);
    let Some(local) = DateTime::from_timestamp_millis(reveal_ms)
        .and_then(|t| t.naive_utc().checked_add_signed(TimeDelta::hours(8)))
    else {
        return vec![];
    };
    let rules = Rules::new(config);
    let mut people: Vec<_> = users
        .iter()
        .filter_map(|u| Person::new(u, config, &rules, local))
        .collect();
    people.sort_by_key(|u| u.account);
    people.dedup_by_key(|u| u.account);
    if rules.v2 && !people.is_empty() {
        // 只改变同优先级下的遍历顺序，同轮重试保持一致。
        let start = reveal_ms.div_euclid(604_800_000) as usize % people.len();
        people.rotate_left(start);
        people.sort_by_key(|p| std::cmp::Reverse(p.missed));
    }
    let mut remaining: Vec<_> = people.iter().map(|p| p.limit).collect();
    let mut graph = graph::Graph::new(people.len());
    let mut standard = BTreeMap::<u32, Vec<(u32, u32)>>::new();
    let mut relaxed = BTreeMap::<u32, Vec<(u32, u32)>>::new();
    for combined in [true, false] {
        let mut index: HashMap<_, Vec<usize>> = HashMap::new();
        let mut seen = vec![usize::MAX; people.len()];
        for (i, b) in people.iter().enumerate() {
            if combined && b.mode != "combined" {
                continue;
            }
            for key in b.keys(combined) {
                for gender in ["male", "female"] {
                    if b.target != "any" && b.target != gender {
                        continue;
                    }
                    for &j in index.get(&(key, gender)).into_iter().flatten() {
                        if j == i || seen[j] == i {
                            continue;
                        }
                        seen[j] = i;
                        let a = &people[j];
                        if (!combined && a.mode == "combined" && b.mode == "combined")
                            || (a.target != "any" && a.target != b.gender)
                            || excluded
                                .contains(&(a.account.min(b.account), a.account.max(b.account)))
                        {
                            continue;
                        }
                        #[cfg(test)]
                        tests::CANDIDATES.update(|n| n + 1);
                        if let Some(score) = assess(a, b, &rules, combined) {
                            let quality = score.quality();
                            let pair = (j as u32, i as u32);
                            if score.relaxed {
                                relaxed.entry(quality).or_default().push(pair);
                            } else {
                                graph.connect(j, i, quality);
                                if a.limit > 1 || b.limit > 1 {
                                    standard.entry(quality).or_default().push(pair);
                                }
                            }
                        }
                    }
                }
                index.entry((key, b.gender)).or_default().push(i);
            }
        }
    }
    // 先用标准边增广首张卡，再把剩余名额给未覆盖的人，最后按分数填充余卡。
    let mut pairs = graph.pairs();
    let first: HashSet<_> = pairs.iter().copied().collect();
    for &(i, j) in &pairs {
        remaining[i] -= 1;
        remaining[j] -= 1;
    }
    let mut highlights = vec![HashSet::new(); people.len()];
    for cover in [true, false] {
        // 首卡覆盖完成后才去重，不能因此让本来有合适对象的人落空。
        if rules.v2 && !cover {
            for &(i, j) in &pairs {
                let material = scoring::highlights(&people[i], &people[j], &rules);
                highlights[i].extend(material.iter().copied());
                highlights[j].extend(material);
            }
        }
        for bucket in standard.values_mut().rev() {
            bucket.retain(|&(a, b)| {
                let (i, j) = (a as usize, b as usize);
                if remaining[i] == 0 || remaining[j] == 0 || first.contains(&(i, j)) {
                    return false;
                }
                if cover && people[i].limit != remaining[i] && people[j].limit != remaining[j] {
                    return true;
                }
                if rules.v2 && !cover {
                    let material = scoring::highlights(&people[i], &people[j], &rules);
                    if [i, j]
                        .iter()
                        .any(|&k| material.iter().all(|x| highlights[k].contains(x)))
                    {
                        return false;
                    }
                    highlights[i].extend(material.iter().copied());
                    highlights[j].extend(material);
                }
                pairs.push((i, j));
                remaining[i] -= 1;
                remaining[j] -= 1;
                false
            });
        }
    }
    // 放宽只用于补首张卡，双方都有卡时不补。先覆盖双方均空的组合。
    for both in [true, false] {
        for bucket in relaxed.values().rev() {
            for &(a, b) in bucket {
                let (i, j) = (a as usize, b as usize);
                let left = people[i].limit == remaining[i];
                let right = people[j].limit == remaining[j];
                if remaining[i] > 0
                    && remaining[j] > 0
                    && (left || right)
                    && (left && right) == both
                {
                    pairs.push((i, j));
                    remaining[i] -= 1;
                    remaining[j] -= 1;
                }
            }
        }
    }
    let mut out = Vec::with_capacity(pairs.len());
    for (i, j) in pairs {
        let (a, b) = (&people[i], &people[j]);
        let (a, b) = if a.account < b.account {
            (a, b)
        } else {
            (b, a)
        };
        if let Some(score) = assess(a, b, &rules, a.mode == "combined" && b.mode == "combined") {
            out.push((a.account, b.account, score.result(a, b, &rules)));
        }
    }
    #[cfg(test)]
    if std::env::var_os("YOUPU_MATCH_N").is_some() {
        println!("MATCH candidates={}", tests::CANDIDATES.get());
    }
    out
}

#[cfg(test)]
mod tests;
