thread_local! {pub(super) static CANDIDATES:std::cell::Cell<usize>=const {std::cell::Cell::new(0)};}

mod load {
    use super::*;
    // 只测纯配对过程。单独进程测量每档包含测试夹具和结果的工作集峰值。
    #[test]
    #[ignore = "synthetic in-memory benchmark"]
    fn synthetic() {
        for n in [100, 1_000, 10_000] {
            if let Ok(size) = std::env::var("YOUPU_MATCH_N")
                && size != n.to_string()
            {
                continue;
            }
            let mut c = config();
            c["items"] = json!(
                (1..=12)
                    .map(|i| json!({"id":format!("q{i}"),
                    "dimension":(["pace","values","communication","expectations"][i%4])}))
                    .collect::<Vec<_>>()
            );
            let people = (0..n)
                .map(|i| {
                    let mut p = person(i as i64, ["friendship", "partner", "combined"][i % 3]);
                    p.data["targetGender"] = json!(["any", "male", "female"][(i / 31) % 3]);
                    p.data["activities"][0]["slots"] = json!([format!("{}:afternoon", i % 7 + 1)]);
                    p.data["allowLowerScore"] = json!(i % 5 == 0);
                    for k in 1..=12 {
                        p.data["answers"][format!("q{k}")] = json!(((i * 19) / (k + 2)) % 3);
                    }
                    p
                })
                .collect::<Vec<_>>();
            CANDIDATES.set(0);
            let start = std::time::Instant::now();
            let pairs = allocate(&people, &HashSet::new(), &c, REVEAL);
            let elapsed = start.elapsed();
            let mut used = HashSet::new();
            for (i, j, _) in &pairs {
                assert!(used.insert(*i) && used.insert(*j));
            }
            assert!(!pairs.is_empty());
            println!(
                "n={n} candidates={} pairs={} unmatched={} elapsed={elapsed:?}",
                CANDIDATES.get(),
                pairs.len(),
                n - used.len()
            );
        }
    }
}

#[test]
fn best_activity_first_and_distinct_fixed_dates() {
    let mut a = person(1, "partner");
    let mut b = person(2, "partner");
    a.data["activities"][0]["slots"] = json!(["2027-01-02:afternoon"]);
    b.data["activities"][0]["slots"] = json!(["2027-01-09:afternoon"]);
    assert!(pair(&a, &b).is_none());
    b.data["activities"][0]["slots"] = json!(["6:afternoon"]);
    b.data["activities"][0]["desiredLevel"] = json!(1);
    let extra = json!({"id":"study","confirmed":true,"slots":["1:morning"],"level":2,"desiredLevel":0,"frequency":2,"goal":"高效"});
    for p in [&mut a, &mut b] {
        p.data["activities"]
            .as_array_mut()
            .unwrap()
            .push(extra.clone());
    }
    let result = pair(&a, &b).unwrap();
    assert_eq!(result["commonActivities"][0]["id"], "study");
    assert_eq!(result["commonActivities"][1]["id"], "ball");
    assert_eq!(result["scores"]["partner"], 100);
}

use super::*;
use serde_json::json;

// 2027-01-01 20:00，星期五，东八区。
const REVEAL: i64 = 1798804800000;

#[test]
fn priority_preserves_both_sides_and_does_not_leak() {
    let mut c = config();
    c["questionVersion"] = json!(2);
    c["friendWeights"] = json!([0, 80, 20, 0, 0]);
    let mut a = person(1, "friendship");
    let mut b = person(2, "friendship");
    b.data["answers"]["q3"] = json!(2);
    a.data["important"] = json!(["q3"]);
    let mut people = [a, b];
    assert!(allocate(&people, &HashSet::new(), &c, REVEAL).is_empty());
    for p in &mut people {
        p.data["allowLowerScore"] = json!(true);
    }
    let pairs = allocate(&people, &HashSet::new(), &c, REVEAL);
    assert_eq!(pairs[0].2["scores"]["friendship"], 69);
    assert_eq!(pairs[0].2["commonCount"], 8);
    assert!(!pairs[0].2.to_string().contains("important"));
    people[1].data["important"] = json!(["q3"]);
    assert_eq!(
        allocate(&people, &HashSet::new(), &c, REVEAL)[0].2["scores"]["friendship"],
        64
    );
    people[0].data["important"] = json!([]);
    people[1].data["important"] = json!([]);
    c["items"][2]["scoring"] = json!("category");
    assert_eq!(
        allocate(&people, &HashSet::new(), &c, REVEAL)[0].2["scores"]["friendship"],
        90
    );
    c["items"][2]["scoring"] = json!("complement");
    assert_eq!(
        allocate(&people, &HashSet::new(), &c, REVEAL)[0].2["scores"]["friendship"],
        100
    );
}

fn config() -> Value {
    json!({
         "items":[{"id":"q1","dimension":"values"},{"id":"q2","dimension":"communication"},
         {"id":"q3","dimension":"expectations"},{"id":"q4","dimension":"pace"},
         {"id":"q5","dimension":"values"},{"id":"q6","dimension":"values"},{"id":"q7","dimension":"values"},{"id":"q8","dimension":"values"}],
         "activities":[{"id":"ball","name":"羽毛球"},{"id":"study","name":"自习"}]
    })
}
fn person(account: i64, mode: &str) -> Candidate {
    Candidate {
        account,
        gender: if account % 2 == 0 { "male" } else { "female" }.into(),
        data: json!({
            "mode":mode,"targetGender":"any","allowLowerScore":false,
            "profile":{"interests":["未公开兴趣"],"showInterests":false},
            "answers":{"q1":0,"q2":2,"q3":0,"q4":0,"q5":0,"q6":0,"q7":0,"q8":0},
            "activities":[{"id":"ball","confirmed":true,"slots":["6:afternoon"],"goal":"健身","level":2,"desiredLevel":0,"frequency":2,"longTerm":true,"note":"私人备注"}]
        }),
    }
}
fn pair(a: &Candidate, b: &Candidate) -> Option<Value> {
    let v = [
        Candidate {
            account: a.account,
            gender: a.gender.clone(),
            data: a.data.clone(),
        },
        Candidate {
            account: b.account,
            gender: b.gender.clone(),
            data: b.data.clone(),
        },
    ];
    allocate(&v, &HashSet::new(), &config(), REVEAL)
        .pop()
        .map(|(_, _, p)| p)
}
#[test]
fn reciprocal_shortlists_respect_actual_count_and_consent() {
    for n in 1..=4 {
        let users = (1..=n)
            .map(|id| {
                let mut p = person(id, "friendship");
                p.data["request"]["confirmThree"] = json!(true);
                p.data["answers"]["q2"] = json!(0);
                p
            })
            .collect::<Vec<_>>();
        let pairs = allocate(&users, &HashSet::new(), &config(), REVEAL);
        assert_eq!(pairs.len(), (n * (n - 1) / 2) as usize);
        for i in 1..=n {
            assert_eq!(
                pairs.iter().filter(|(a, b, _)| i == *a || i == *b).count(),
                (n - 1) as usize
            );
        }
    }
    let users = (1..=8)
        .map(|id| {
            let mut p = person(id, "friendship");
            p.data["request"]["confirmThree"] = json!(id != 1);
            p.data["answers"]["q2"] = json!(0);
            p
        })
        .collect::<Vec<_>>();
    let pairs = allocate(&users, &HashSet::from([(1, 2)]), &config(), REVEAL);
    let mut seen = HashSet::new();
    for &(a, b, _) in &pairs {
        assert!(a < b && (a, b) != (1, 2) && seen.insert((a, b)));
    }
    for i in 1..=8 {
        let count = pairs.iter().filter(|(a, b, _)| i == *a || i == *b).count();
        assert!(count <= if i == 1 { 1 } else { 3 });
    }
}

#[test]
fn combined_and_bilateral_gender() {
    let mut users = [
        person(1, "combined"),
        person(2, "partner"),
        person(3, "combined"),
    ];
    let result = allocate(&users, &HashSet::new(), &config(), REVEAL);
    assert_eq!(result.len(), 1);
    assert_eq!((result[0].0, result[0].1), (1, 3));
    assert_eq!(result[0].2["resultMode"], "combined");
    users[0].data["targetGender"] = json!("male");
    let result = pair(&users[0], &users[1]).unwrap();
    assert_eq!(result["resultMode"], "partner");
    assert!(result["scores"].get("friendship").is_none());
    users[1].data["targetGender"] = json!("male");
    assert!(pair(&users[0], &users[1]).is_none());
    users[1].gender.clear();
    users[1].data["targetGender"] = json!("any");
    users[0].data["targetGender"] = json!("any");
    assert!(pair(&users[1], &users[0]).is_none());
}

#[test]
fn mode_and_exclusion_boundaries() {
    let a = person(1, "partner");
    let b = person(2, "friendship");
    assert!(pair(&a, &b).is_none());
    let c = person(3, "combined");
    assert_eq!(pair(&b, &c).unwrap()["resultMode"], "friendship");
    assert!(
        allocate(
            &[c, b, a],
            &HashSet::from([(1, 3), (2, 3)]),
            &config(),
            REVEAL
        )
        .is_empty()
    );
}

#[test]
fn slot_compatibility_and_no_combined_downgrade() {
    let a = person(1, "combined");
    let mut b = person(2, "combined");
    for slot in [
        "5:afternoon",
        "2027-01-01:afternoon",
        "2026-12-26:afternoon",
        "2027-01-02:evening",
    ] {
        b.data["activities"][0]["slots"] = json!([slot]);
        assert!(pair(&a, &b).is_none());
    }
    for slot in ["2027-01-02:afternoon", "any", "6:afternoon"] {
        b.data["activities"][0]["slots"] = json!([slot]);
        let result = pair(&a, &b).unwrap();
        assert_eq!(result["commonActivities"][0]["name"], "羽毛球");
        assert!(
            result["commonActivities"][0]["time"]
                .as_str()
                .unwrap()
                .contains("下午")
        );
        assert!(!result.to_string().contains("私人"));
        assert!(!result.to_string().contains("未公开"));
    }
    b.data["activities"][0]["id"] = json!("study");
    assert!(pair(&a, &b).is_none());
}

#[test]
fn missing_data_normalizes_and_lower_threshold_requires_both() {
    let mut a = person(1, "friendship");
    let mut b = person(2, "friendship");
    a.data["profile"] = json!({});
    b.data["profile"] = json!({});
    a.data["answers"] = json!({"q1":0});
    b.data["answers"] = json!({"q1":0});
    assert!(pair(&a, &b).is_none());
    a.data["allowLowerScore"] = json!(true);
    b.data["allowLowerScore"] = json!(true);
    for answers in [
        json!({"q1":0,"q2":2,"q3":0}),
        json!({"q1":0,"q5":0,"q6":0,"q7":0}),
    ] {
        a.data["answers"] = answers.clone();
        b.data["answers"] = answers;
        assert!(pair(&a, &b).is_none());
    }
    a.data["answers"] = json!({"q1":0,"q2":2,"q3":0,"q4":0});
    b.data["answers"] = a.data["answers"].clone();
    assert_eq!(pair(&a, &b).unwrap()["scores"]["friendship"], 75);
    a.data["answers"] = json!({"q1":0,"q5":0,"q3":0,"q4":0});
    b.data["answers"] = json!({"q1":1,"q5":1,"q3":1,"q4":1});
    b.data["allowLowerScore"] = json!(false);
    assert!(pair(&a, &b).is_none());
    b.data["allowLowerScore"] = json!(true);
    let result = pair(&a, &b).unwrap();
    assert_eq!(result["scores"]["friendship"], 50);
    assert_eq!(result["relaxed"], true);
    b.data["answers"]["q1"] = json!(2);
    assert!(pair(&a, &b).is_none());
}

#[test]
fn flexible_requires_a_concrete_peer_and_confirmed_preferences() {
    let mut a = person(1, "partner");
    let mut b = person(2, "partner");
    a.data["activities"][0]["slots"] = json!(["any"]);
    assert!(pair(&a, &b).is_some());
    b.data["activities"][0]["slots"] = json!(["any"]);
    assert!(pair(&a, &b).is_none());
    b.data["activities"][0]["slots"] = json!(["6:evening"]);
    b.data["activities"][0]["confirmed"] = json!(false);
    assert!(pair(&a, &b).is_none());
    b.data["activities"][0] =
        json!({"id":"ball","slots":["6:evening"],"confirmed":true,"goal":"健身"});
    b.data["answers"] = json!({});
    assert!(pair(&a, &b).is_none());
}

#[test]
fn relaxed_never_displaces_standard_or_fills_both_sides() {
    let mut users = (1..=5)
        .map(|id| person(id, "friendship"))
        .collect::<Vec<_>>();
    for (i, u) in users.iter_mut().enumerate() {
        u.data["request"]["confirmThree"] = json!(true);
        u.data["allowLowerScore"] = json!(true);
        u.data["profile"] = json!({});
        let v = if i < 2 { 0 } else { 1 };
        u.data["answers"] = json!({"q1":v,"q5":v,"q3":v,"q4":v});
    }
    let pairs = allocate(&users, &HashSet::new(), &config(), REVEAL);
    assert_eq!(pairs.len(), 4);
    assert!(pairs.iter().all(|p| p.2["relaxed"] == false));
    let pairs = allocate(&users, &HashSet::from([(3, 5), (4, 5)]), &config(), REVEAL);
    assert_eq!(pairs.len(), 3);
    assert_eq!(
        pairs
            .iter()
            .filter(|p| p.2["relaxed"] == true && p.1 == 5)
            .count(),
        1
    );
}

#[test]
fn scoring_tracks_actual_sources() {
    let mut a = person(1, "friendship");
    let mut b = person(2, "friendship");
    a.data["portrait"] =
        json!({"friendship":{"values":["私人标签"]},"sourceCategories":["journal","invalid"]});
    let result = pair(&a, &b).unwrap();
    assert_eq!(result["scores"]["friendship"], 100);
    assert!(!result["sourceA"].to_string().contains("journal"));
    b.data["portrait"] = json!({"friendship":{"values":["私人标签"]},"sourceCategories":["focus"]});
    let result = pair(&a, &b).unwrap();
    assert!(result["sourceA"].to_string().contains("journal"));
    assert!(!result.to_string().contains("invalid"));
    assert!(!result.to_string().contains("私人"));
    assert!(result["sourceB"].to_string().contains("focus"));
}

// 八道共同题只在两个维度计分，第一维度满分，第二维度零分。
// 调整各自权重即可构造精确边界，避免只验证展示时的整数分。
#[test]
fn score_boundaries_use_unrounded_points_and_both_modes() {
    let mut c = config();
    c["items"] = json!(
        (1..=8)
            .map(
                |n| json!({"id":format!("a{n}"),"dimension":if n<=4{"values"}else{"expectations"}})
            )
            .collect::<Vec<_>>()
    );
    let mut users = [person(1, "combined"), person(2, "combined")];
    for (i, u) in users.iter_mut().enumerate() {
        u.data["allowLowerScore"] = json!(true);
        for n in 1..=8 {
            u.data["answers"][format!("a{n}")] = json!(if n <= 4 { 0 } else { i * 2 });
        }
    }
    for (numerator, other, expected) in [
        (49, 51, None),
        (99, 100, None),
        (50, 50, Some(true)),
        (69, 31, Some(true)),
        (30, 13, Some(true)),
        (70, 30, Some(false)),
    ] {
        c["friendWeights"] = json!([numerator, 0, other, 0, 0]);
        let result = allocate(&users, &HashSet::new(), &c, REVEAL);
        assert_eq!(
            result.first().map(|p| p.2["relaxed"] == true),
            expected,
            "weights {numerator}, {other}"
        );
    }
    users[0].data["allowLowerScore"] = json!(false);
    c["friendWeights"] = json!([30, 0, 13, 0, 0]);
    assert!(allocate(&users, &HashSet::new(), &c, REVEAL).is_empty());
    c["friendWeights"] = json!([70, 0, 30, 0, 0]);
    assert_eq!(allocate(&users, &HashSet::new(), &c, REVEAL).len(), 1);
}

#[test]
fn sparse_first_cards_beat_extra_high_score_cards() {
    // 少数活动当中，只有一个人有时间与 5 号同学配对。
    let mut users = (1..=5).map(|id| person(id, "partner")).collect::<Vec<_>>();
    for u in &mut users {
        u.data["request"]["confirmThree"] = json!(true);
    }
    users[4].data["activities"][0]["goal"] = json!("娱乐");
    let pairs = allocate(
        &users,
        &HashSet::from([(2, 5), (3, 5), (4, 5)]),
        &config(),
        REVEAL,
    );
    assert!(pairs.iter().any(|p| (p.0, p.1) == (1, 5)));
    assert!((1..=5).all(|id| pairs.iter().any(|p| p.0 == id || p.1 == id)));
}

#[test]
fn new_reasons_for_extra_cards_and_fair_ties() {
    let mut c = config();
    c["questionVersion"] = json!(2);
    let mut people = (1..=4)
        .map(|id| person(id, "friendship"))
        .collect::<Vec<_>>();
    for p in &mut people {
        p.data["request"] = json!({"confirmThree":true});
    }
    let same = allocate(&people, &HashSet::new(), &c, REVEAL);
    assert_eq!(same.len(), 2);
    for p in &mut people {
        p.data["profile"]["showInterests"] = json!(true);
        p.data["profile"]["interests"] = json!([
            "共同兴趣",
            format!("兴趣{}", p.account % 2),
            format!("主题{}", p.account % 3)
        ]);
    }
    let pairs = allocate(&people, &HashSet::new(), &c, REVEAL);
    assert!(
        pairs
            .iter()
            .all(|(a, b, r)| a < b && r["reasons"].as_array().unwrap().len() <= 2)
    );
    people.pop();
    for p in &mut people {
        p.data["request"] = json!({});
        p.data["profile"] = json!({});
    }
    people[2].data["emptyRounds"] = json!(3);
    let result = allocate(&people, &HashSet::new(), &c, REVEAL);
    assert_eq!(result[0].1, 3);
    assert_eq!(result, allocate(&people, &HashSet::new(), &c, REVEAL));
    let excluded = HashSet::from([(1, 3), (2, 3)]);
    let excluded_result = allocate(&people, &excluded, &c, REVEAL);
    assert_eq!((excluded_result[0].0, excluded_result[0].1), (1, 2));
}
