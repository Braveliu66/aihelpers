use super::{Person, activities::Activity, strings, text};
use serde_json::{Value, json};

pub(super) struct Rules<'a> {
    pub questions: Vec<(&'a str, usize)>,
    friend: [u32; 5],
    partner: [u32; 5],
    normal: u32,
    relaxed: u32,
}

impl<'a> Rules<'a> {
    pub fn new(config: &'a Value) -> Self {
        let read = |v: &Value, default| {
            v.as_u64()
                .filter(|&n| n <= 100)
                .map_or(default, |n| n as u32)
        };
        let weights = |key: &str, defaults: [u32; 5]| {
            std::array::from_fn(|i| read(&config[key][i], defaults[i]))
        };
        let questions = config["items"]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(|row| {
                let dim = match text(&row["dimension"]) {
                    "values" => 0,
                    "communication" => 1,
                    "expectations" => 2,
                    "pace" => 4,
                    _ => return None,
                };
                Some((text(&row["id"]), dim))
            })
            .collect();
        let normal = read(&config["threshold"], 70);
        Self {
            questions,
            friend: weights("friendWeights", [35, 30, 15, 10, 10]),
            partner: weights("partnerWeights", [30, 25, 15, 15, 15]),
            normal,
            relaxed: normal.min(read(&config["relaxed"], 50)),
        }
    }
}

const ANSWERS: u8 = 1;
const PORTRAIT: u8 = 2;
const INTERESTS: u8 = 4;
const ACTIVITY: u8 = 8;

#[derive(Clone, Copy, Default)]
struct Dimension {
    sum: u32,
    count: u32,
    sources: u8,
}

impl Dimension {
    fn add(&mut self, score: u32, source: u8) {
        self.sum += score;
        self.count += 1;
        self.sources |= source;
    }
    fn tags(&mut self, a: &[&str], b: &[&str], source: u8) {
        if a.is_empty() || b.is_empty() {
            return;
        }
        let common = a.iter().filter(|s| b.contains(s)).count();
        self.add((200 * common / (a.len() + b.len())) as u32, source);
    }
}

#[derive(Clone, Copy)]
struct Score {
    value: u32,
    sources: u8,
}

fn weighted(dim: &[Dimension; 5], weights: &[u32; 5]) -> Option<Score> {
    let (mut points, mut total, mut sources) = (0, 0, 0);
    for (d, &w) in dim.iter().zip(weights) {
        if d.count > 0 && w != 0 {
            points += (w * d.sum + d.count / 2) / d.count;
            total += w;
            sources |= d.sources;
        }
    }
    (total > 0).then(|| Score {
        value: (points + total / 2) / total,
        sources,
    })
}

fn friendship(a: &Person, b: &Person, rules: &Rules) -> [Dimension; 5] {
    let mut d = [Dimension::default(); 5];
    for (&(id, dim), (&x, &y)) in rules.questions.iter().zip(a.answers.iter().zip(&b.answers)) {
        if let (Some(x), Some(y)) = (x, y) {
            // 分享与倾听互补，其他题依照选项距离计分。
            let value = if id == "q2" {
                if x != y || x == 2 { 100 } else { 60 }
            } else {
                100 - 50 * x.abs_diff(y) as u32
            };
            d[dim].add(value, ANSWERS);
        }
    }
    d[0].tags(&a.values, &b.values, PORTRAIT);
    d[1].tags(&a.communication, &b.communication, PORTRAIT);
    d[2].tags(&a.preference, &b.preference, PORTRAIT);
    d[3].tags(&a.interests, &b.interests, INTERESTS);
    d[3].tags(&a.ai_interests, &b.ai_interests, PORTRAIT);
    d
}

fn activity_score(
    a: &Activity,
    b: &Activity,
    mut dim: [Dimension; 5],
    weights: &[u32; 5],
) -> Option<Score> {
    dim[0].add(a.time_score(b)?, ACTIVITY);
    if !a.goal.is_empty() && !b.goal.is_empty() {
        dim[1].add(if a.goal == b.goal { 100 } else { 40 }, ACTIVITY);
    }
    if a.frequency > 0 && b.frequency > 0 {
        dim[2].add(
            100u32.saturating_sub(50 * a.frequency.abs_diff(b.frequency) as u32),
            ACTIVITY,
        );
    }
    dim[2].add(if a.long_term == b.long_term { 100 } else { 20 }, ACTIVITY);
    for (desired, actual) in [(a.desired, b.level), (b.desired, a.level)] {
        if actual > 0 {
            dim[3].add(
                if desired == 0 {
                    100
                } else {
                    100u32.saturating_sub(50 * desired.abs_diff(actual) as u32)
                },
                ACTIVITY,
            );
        }
    }
    weighted(&dim, weights)
}

pub(super) struct Assessment {
    friend: Option<Score>,
    partner: Option<Score>,
    partner_dims: [Dimension; 5],
}

impl Assessment {
    pub fn quality(&self) -> u16 {
        let x = self.friend.map_or(0, |s| s.value as u16);
        let y = self.partner.map_or(0, |s| s.value as u16);
        // 综合先比较短板，再比较另一项。单项配对使用唯一分数。
        x.min(y) * 101 + x.max(y)
    }

    pub fn result(&self, a: &Person, b: &Person, rules: &Rules) -> Value {
        let mut scores = json!({});
        let mut reasons = vec![];
        let mut activities = vec![];
        let mut sources = 0;
        let mut mode = "friendship";
        if let Some(score) = self.friend {
            scores["friendship"] = json!(score.value);
            sources |= score.sources;
            if score.sources & ANSWERS != 0 {
                reasons.push("你们在本轮问答中有相近或互补的相处偏好");
            }
            if score.sources & INTERESTS != 0
                && a.show_interests
                && b.show_interests
                && a.interests.iter().any(|s| b.interests.contains(s))
            {
                reasons.push("你们有共同公开的兴趣");
            }
        }
        if let Some(score) = self.partner {
            scores["partner"] = json!(score.value);
            sources |= score.sources;
            mode = if self.friend.is_some() {
                "combined"
            } else {
                "partner"
            };
            reasons.push("你们想一起做的事和可用时间有交集");
            for (x, y) in common(a, b) {
                if let Some(v) = activity_score(x, y, self.partner_dims, &rules.partner) {
                    activities.push((v.value, json!({"id":x.id,"name":x.name,"time":x.when(y)})));
                }
            }
        }
        if reasons.is_empty() {
            reasons.push("你们确认的交友偏好达到了本轮匹配条件");
        }
        activities.sort_by_key(|item| std::cmp::Reverse(item.0));
        let activities = activities
            .into_iter()
            .map(|(_, item)| item)
            .collect::<Vec<_>>();
        json!({"resultMode":mode,"scores":scores,"commonActivities":activities,"reasons":reasons,
            "sourceA":source_labels(a,sources),"sourceB":source_labels(b,sources)})
    }
}

fn source_labels(user: &Person, mask: u8) -> Vec<&'static str> {
    let mut src = vec![];
    for (key, flag) in [
        ("profile", 0),
        ("questionnaire", ANSWERS),
        ("interests", INTERESTS),
        ("journal", 0),
        ("focus", 0),
        ("tasks", 0),
        ("activities", ACTIVITY),
    ] {
        if mask & flag != 0 || (mask & PORTRAIT != 0 && strings(user.sources).any(|s| s == key)) {
            src.push(key);
        }
    }
    src
}

fn common<'a>(
    a: &'a Person<'_>,
    b: &'a Person<'_>,
) -> impl Iterator<Item = (&'a Activity<'a>, &'a Activity<'a>)> {
    a.activities
        .iter()
        .filter_map(move |x| b.activities.iter().find(|y| x.id == y.id).map(|y| (x, y)))
}

pub(super) fn assess(a: &Person, b: &Person, rules: &Rules, combined: bool) -> Option<Assessment> {
    let threshold = if a.relaxed && b.relaxed {
        rules.relaxed
    } else {
        rules.normal
    };
    let friend_dims = friendship(a, b, rules);
    let friend = if combined || a.mode == "friendship" || b.mode == "friendship" {
        Some(weighted(&friend_dims, &rules.friend).filter(|s| s.value >= threshold)?)
    } else {
        None
    };
    let mut partner_dims = [Dimension::default(); 5];
    let partner = if combined || a.mode == "partner" || b.mode == "partner" {
        partner_dims[1].tags(&a.goals, &b.goals, PORTRAIT);
        partner_dims[2].tags(&a.pace, &b.pace, PORTRAIT);
        partner_dims[4] = friend_dims[1];
        Some(
            common(a, b)
                .filter_map(|(x, y)| activity_score(x, y, partner_dims, &rules.partner))
                .max_by_key(|s| s.value)
                .filter(|s| s.value >= threshold)?,
        )
    } else {
        None
    };
    Some(Assessment {
        friend,
        partner,
        partner_dims,
    })
}
