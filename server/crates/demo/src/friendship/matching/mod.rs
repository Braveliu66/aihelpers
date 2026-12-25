use chrono::{DateTime, NaiveDateTime, TimeDelta};
use serde_json::Value;
use std::collections::{HashMap, HashSet};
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
    gender: &'a str,
    target: &'a str,
    mode: &'a str,
    relaxed: bool,
    answers: Vec<Option<u8>>,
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
            .map(|&(id, _)| {
                d["answers"][id]
                    .as_u64()
                    .filter(|&x| x <= 2)
                    .map(|x| x as u8)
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
    let mut matched = vec![false; people.len()];
    let mut out = Vec::new();
    for combined in [true, false] {
        let mut graph = graph::Graph::new(people.len());
        let mut index: HashMap<_, Vec<usize>> = HashMap::new();
        let mut seen = vec![usize::MAX; people.len()];
        for (i, b) in people.iter().enumerate() {
            if matched[i] || (combined && b.mode != "combined") {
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
                            || excluded.contains(&(a.account, b.account))
                        {
                            continue;
                        }
                        #[cfg(test)]
                        tests::CANDIDATES.update(|n| n + 1);
                        if let Some(score) = assess(a, b, &rules, combined) {
                            graph.connect(j, i, score.quality());
                        }
                    }
                }
                index.entry((key, b.gender)).or_default().push(i);
            }
        }
        for (i, j) in graph.pairs() {
            let (a, b) = (&people[i], &people[j]);
            if let Some(score) = assess(a, b, &rules, combined) {
                out.push((a.account, b.account, score.result(a, b, &rules)));
                matched[i] = true;
                matched[j] = true;
            }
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
