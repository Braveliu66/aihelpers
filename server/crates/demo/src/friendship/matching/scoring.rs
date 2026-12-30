use super::{Person, activities::Activity, strings, text};
use serde_json::{Value, json};

pub(super) struct Rules<'a> {
    pub questions: Vec<(&'a str, usize, &'a str)>,
    pub v2: bool,
    friend: [u32; 5],
    partner: [u32; 5],
    normal: f64,
    relaxed: f64,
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
                Some((text(&row["id"]), dim, text(&row["scoring"])))
            })
            .collect();
        let normal = read(&config["threshold"], 70).max(70);
        Self {
            questions,
            v2: config.get("questionVersion").is_some(),
            friend: weights("friendWeights", [35, 30, 15, 10, 10]),
            partner: weights("partnerWeights", [30, 25, 15, 15, 15]),
            normal: normal as f64,
            relaxed: read(&config["relaxed"], 50).clamp(50, 70) as f64,
        }
    }
}

const ANSWERS: u8 = 1;
const PORTRAIT: u8 = 2;
const INTERESTS: u8 = 4;
const ACTIVITY: u8 = 8;

#[derive(Clone, Copy, Default)]
struct Dimension {
    sum: f64,
    count: u32,
    sources: u8,
}

impl Dimension {
    fn add(&mut self, score: impl Into<f64>, source: u8) {
        self.sum += score.into();
        self.count += 1;
        self.sources |= source;
    }
    fn tags(&mut self, a: &[&str], b: &[&str], source: u8) {
        if a.is_empty() || b.is_empty() {
            return;
        }
        let common = a.iter().filter(|s| b.contains(s)).count();
        self.add(200.0 * common as f64 / (a.len() + b.len()) as f64, source);
    }
}

#[derive(Clone, Copy)]
struct Score {
    value: f64,
    evidence: u32,
    sources: u8,
}

fn weighted(dim: &[Dimension; 5], weights: &[u32; 5]) -> Option<Score> {
    let (mut points, mut total, mut sources) = (0.0, 0, 0);
    for (d, &w) in dim.iter().zip(weights) {
        if d.count > 0 && w != 0 {
            points += w as f64 * d.sum / d.count as f64;
            total += w;
            sources |= d.sources;
        }
    }
    (total > 0).then(|| Score {
        value: points / total as f64,
        evidence: dim.iter().map(|d| d.count).sum(),
        sources,
    })
}

struct Comparison {
    dims: [Dimension; 5],
    count: u32,
    coverage: u32,
    priority: [Dimension; 2],
    similar: u8,
}
impl Comparison {
    fn personal(&self, base: f64) -> f64 {
        let [a, b] = self.priority.map(|p| {
            if p.count == 0 {
                base
            } else {
                0.8 * base + 0.2 * p.sum / f64::from(p.count)
            }
        });
        if a == b {
            a
        } else {
            (2.0 * a.min(b) + a.max(b)) / 3.0
        }
    }
}
fn friendship(a: &Person, b: &Person, rules: &Rules) -> Comparison {
    let mut count = 0;
    let mut dimensions = 0u32;
    let mut d = [Dimension::default(); 5];
    let mut priority = [Dimension::default(); 2];
    for (&(id, dim, kind), (&x, &y)) in rules.questions.iter().zip(a.answers.iter().zip(&b.answers))
    {
        if let (Some(x), Some(y)) = (x, y) {
            let ((x, star_a), (y, star_b)) = (x, y);
            let value = match kind {
                "complement" => {
                    if x != y || x == 2 {
                        100
                    } else {
                        60
                    }
                }
                "category" => {
                    if x == y {
                        100
                    } else {
                        50
                    }
                }
                "" if id == "q2" => {
                    if x != y || x == 2 {
                        100
                    } else {
                        60
                    }
                }
                _ => 100 - 50 * x.abs_diff(y) as u32,
            };
            if star_a {
                priority[0].add(value, ANSWERS);
            }
            if star_b {
                priority[1].add(value, ANSWERS);
            }
            d[dim].add(value, ANSWERS);
            count += 1;
            dimensions |= 1 << dim;
        }
    }
    // 只用共同作答的维度给出解释。授权画像不得被用来倒推私人答案。
    let similar = d.iter().enumerate().fold(0u8, |mask, (i, d)| {
        if d.count >= 2 && d.sum >= 80.0 * f64::from(d.count) {
            mask | (1 << i)
        } else {
            mask
        }
    });
    d[0].tags(&a.values, &b.values, PORTRAIT);
    d[1].tags(&a.communication, &b.communication, PORTRAIT);
    d[2].tags(&a.preference, &b.preference, PORTRAIT);
    d[3].tags(&a.interests, &b.interests, INTERESTS);
    d[3].tags(&a.ai_interests, &b.ai_interests, PORTRAIT);
    Comparison {
        dims: d,
        count,
        coverage: dimensions.count_ones(),
        priority,
        similar,
    }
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
    if let (Some(x), Some(y)) = (a.long_term, b.long_term) {
        dim[2].add(if x == y { 100 } else { 20 }, ACTIVITY);
    }
    for (desired, actual) in [(a.desired, b.level), (b.desired, a.level)] {
        if actual > 0 && desired > 0 {
            dim[3].add(
                100u32.saturating_sub(50 * desired.abs_diff(actual) as u32),
                ACTIVITY,
            );
        }
    }
    if dim[1..].iter().filter(|v| v.count != 0).count() < 2 {
        return None;
    }
    weighted(&dim, weights)
}

pub(super) struct Assessment {
    pub relaxed: bool,
    friend: Option<Score>,
    partner: Option<Score>,
    partner_dims: [Dimension; 5],
    common_count: u32,
    similar: u8,
}

impl Assessment {
    pub fn quality(&self) -> u32 {
        // 仅排序时分桶。门槛始终用校准后的原始分数。
        let x = self.friend.or(self.partner).unwrap();
        let y = self.partner.unwrap_or(x);
        let low = (x.value.min(y.value) * 10.0) as u32;
        let high = (x.value.max(y.value) * 10.0) as u32;
        let evidence =
            self.friend.map_or(0, |s| s.evidence) + self.partner.map_or(0, |s| s.evidence);
        (low * 1001 + high) * 64 + evidence.min(63)
    }

    pub fn result(&self, a: &Person, b: &Person, rules: &Rules) -> Value {
        let mut scores = json!({});
        let mut reasons = vec![];
        let mut activities = vec![];
        let mut sources = 0;
        let mut mode = "friendship";
        if let Some(score) = self.friend {
            scores["friendship"] = json!(score.value.floor() as u32);
            sources |= score.sources;
            if !rules.v2 && score.sources & ANSWERS != 0 {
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
            scores["partner"] = json!(score.value.floor() as u32);
            sources |= score.sources;
            mode = if self.friend.is_some() {
                "combined"
            } else {
                "partner"
            };
            reasons.insert(0, "你们想一起做的事和可用时间有交集");
            for (x, y) in common(a, b) {
                if let Some(v) = activity_score(x, y, self.partner_dims, &rules.partner)
                    && v.value
                        >= if self.relaxed {
                            rules.relaxed
                        } else {
                            rules.normal
                        }
                {
                    activities.push((v.value, json!({"id":x.id,"name":x.name,"time":x.when(y)})));
                }
            }
        }
        if rules.v2 && self.friend.is_some() {
            for (bit, label) in [
                (0, "你们在意的事情很相近"),
                (1, "你们的沟通方式合拍"),
                (2, "你们对朋友相处方式的期待很接近"),
                (4, "你们的生活节奏相近"),
            ] {
                if self.similar & (1 << bit) != 0 {
                    reasons.push(label);
                }
            }
        }
        reasons.truncate(2);
        if reasons.is_empty() {
            reasons.push("你们确认的交友偏好达到了本轮匹配条件");
        }
        activities.sort_by(|a, b| b.0.total_cmp(&a.0));
        let activities = activities
            .into_iter()
            .map(|(_, item)| item)
            .collect::<Vec<_>>();
        json!({"resultMode":mode,"commonCount":self.common_count,"relaxed":self.relaxed,"scores":scores,"commonActivities":activities,"reasons":reasons,
            "sourceA":source_labels(a,sources),"sourceB":source_labels(b,sources)})
    }
}

// 仅用双方授权公开的兴趣、达标活动、共同作答的高分维度去重。
#[derive(PartialEq, Eq, Hash, Clone, Copy)]
pub(super) enum Highlight<'a> {
    Interest(&'a str),
    Activity(&'a str),
    Dimension(u8),
}
pub(super) fn highlights<'a>(
    a: &'a Person<'a>,
    b: &'a Person<'a>,
    rules: &Rules,
) -> Vec<Highlight<'a>> {
    let mut out = Vec::new();
    let both = a.mode == "combined" && b.mode == "combined";
    if let Some(score) = assess(a, b, rules, both) {
        if score.friend.is_some() {
            if a.show_interests && b.show_interests {
                out.extend(
                    a.interests
                        .iter()
                        .filter(|s| b.interests.contains(s))
                        .map(|s| Highlight::Interest(s)),
                );
            }
            for bit in 0..5 {
                if score.similar & (1 << bit) != 0 {
                    out.push(Highlight::Dimension(bit));
                }
            }
        }
        if score.partner.is_some() {
            for (x, y) in common(a, b) {
                if activity_score(x, y, score.partner_dims, &rules.partner)
                    .is_some_and(|v| v.value >= rules.normal)
                {
                    out.push(Highlight::Activity(x.id));
                }
            }
        }
    }
    out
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
    let comparison = friendship(a, b, rules);
    let Comparison {
        dims: friend_dims,
        count,
        coverage: dimensions,
        ..
    } = comparison;
    let friend = if combined || a.mode == "friendship" || b.mode == "friendship" {
        if count < 4 || dimensions < 2 {
            return None;
        }
        let mut score = weighted(&friend_dims, &rules.friend)?;
        score.value = comparison.personal(score.value);
        if score.value > 50.0 {
            score.value = 50.0 + (score.value - 50.0) * count.min(8) as f64 / 8.0;
        }
        if score.value < threshold {
            return None;
        }
        Some(score)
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
                .max_by(|x, y| {
                    x.value
                        .total_cmp(&y.value)
                        .then(x.evidence.cmp(&y.evidence))
                })
                .filter(|s| s.value >= threshold)?,
        )
    } else {
        None
    };
    let relaxed = [friend, partner]
        .into_iter()
        .flatten()
        .any(|s| s.value < rules.normal);
    Some(Assessment {
        relaxed,
        friend,
        partner,
        partner_dims,
        common_count: if friend.is_some() { count } else { 0 },
        similar: comparison.similar,
    })
}
