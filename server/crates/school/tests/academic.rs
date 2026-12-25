use youpu_school::academic::*;
#[test]
fn school_week_uses_both_dates_from_title() {
    assert_eq!(
        week_dates("周课表(12/28-01/03)").unwrap(),
        [
            "12/28", "12/29", "12/30", "12/31", "01/01", "01/02", "01/03"
        ]
    );
    assert_eq!(week_dates("周课表(02/26-03/03)").unwrap()[3], "02/29");
    assert_eq!(week_dates("周课表(02/26-03/04)").unwrap()[3], "03/01");
    for bad in [
        "周课表",
        "(12/21-12/28)",
        "(02/30-03/07)",
        "(04/28-05/03)",
        "(12/31-02/06)",
    ] {
        assert!(week_dates(bad).is_err());
    }
}
#[test]
fn same_slot_courses_keep_shared_and_separate_rooms() {
    use serde_json::json;
    let mut grid = vec![json!([
        "",
        "星期一",
        "星期二",
        "星期三",
        "星期四",
        "星期五",
        "星期六",
        "星期日"
    ])];
    for first in (1..12).step_by(2) {
        grid.push(json!([
            "",
            format!("{}-{}", first, first + 1),
            "",
            "",
            "",
            "",
            "",
            "",
            ""
        ]));
    }
    grid[1][2] =
        json!("课程一\n甲[1，3]周，乙[2]周，[4]周\nC-1\n课程二\n丙[5]周\nA-1，丁[6，7]周\nB-2");
    grid[2][2] = json!("课程三\n戊[1-3周]");
    let r = schedule(&json!({"options":{"xnxq":["学期"]},"grid":grid})).unwrap();
    let entries = &r.data["entries"];
    assert_eq!(
        entries[0]["sessions"],
        json!([
            {"teacher":"甲","weeks":[1,3],"place":"C-1"},
            {"teacher":"乙","weeks":[2],"place":"C-1"},
            {"teacher":"乙","weeks":[4],"place":"C-1"}
        ])
    );
    assert_eq!(
        entries[1]["sessions"],
        json!([
            {"teacher":"丙","weeks":[5],"place":"A-1"},
            {"teacher":"丁","weeks":[6,7],"place":"B-2"}
        ])
    );
    assert_eq!(entries[2]["sessions"][0]["place"], "");
}
#[test]
fn unavailable_term_is_not_empty() {
    assert!(unavailable("当前学期查询功能尚未开放!"));
    assert!(unavailable(" 当前学期查询功能尚未开放！ "));
    assert!(!unavailable("确认报名？"));
}
#[test]
fn periods_and_paging() {
    assert_eq!(weeks("1，3-5，8周").unwrap(), vec![1, 3, 4, 5, 8]);
    assert!(weeks("3-1周").is_err());
    assert!(weeks("未知").is_err());
    assert!(complete_pages(&[1, 2, 2], 3, 30, 30).is_err());
    assert!(complete_pages(&[1, 2, 3], 3, 29, 30).is_err());
    complete_pages(&[1, 2, 3], 3, 30, 30).unwrap();
}

#[test]
fn exam_times_do_not_include_weekday() {
    let v = serde_json::json!({"pages":1,"list":[{"headers":["课程名称","课程代码","考试地点","座位号","考试具体时间","考试时间段"],"data":[["示例","X","","","2026年01月01日(第1周 星期四)09:00-10:00","期末"]]}]});
    let r = exam_records(&v, "甲").unwrap();
    assert_eq!(r[0].data["start"], "09:00");
    assert_eq!(r[0].data["end"], "10:00");
}

#[test]
fn exam_pages_preserve_multiple_sittings_and_reject_incomplete_results() {
    use serde_json::json;
    let page = |number, room: &str| {
        json!({
            "page":number,"pages":2,"size":1,
            "options":{"xnxq":["秋季"],"kssjd":["补考"]},
            "list":[{"headers":["课程名称","课程代码","考试地点","座位号","考试具体时间","考试时间段"],
                     "data":[["甲","A",room,"","待定","补考"]]}]
        })
    };
    let first = page(1, "东楼");
    let second = page(2, "西楼");
    let records = exam_page_records(&[first.clone(), second.clone()], "秋季").unwrap();
    assert_eq!(records.len(), 2);
    assert_ne!(records[0].item, records[1].item);
    assert_eq!(records[1].data["pending"], true);
    assert!(exam_page_records(std::slice::from_ref(&first), "秋季").is_err());
    assert!(exam_page_records(&[first.clone(), page(2, "东楼")], "秋季").is_err());
    assert!(exam_page_records(&[second.clone(), first.clone()], "秋季").is_err());
    let mut drift = second.clone();
    drift["options"]["kssjd"][0] = json!("-全部-");
    assert!(exam_page_records(&[first, drift], "秋季").is_err());
}
