use youpu_school::grades::{Snapshot, parse};

fn sample() -> Snapshot {
    let summary = [
        ("您的平均学分绩为：", "80.00"),
        ("专业排名为：", "1/2"),
        ("∑考试课学分绩：", "160"),
        ("∑考试课学分数：", "2"),
        ("考查课不及格学分数：", "0"),
        ("计算学期数：", "7"),
    ]
    .map(|(label, value)| (label.to_owned(), value.to_owned()))
    .to_vec();
    let rows = [
        [
            "学年学期",
            "课程代码",
            "课程名称",
            "课程性质",
            "课程类别",
            "开课院系",
            "是否考试课",
            "学分",
            "成绩",
            "学分绩",
        ],
        [
            "甲",
            "X",
            "示例课",
            "必修",
            "示例",
            "示例系",
            "是",
            "2",
            "80",
            "160",
        ],
        [
            "乙",
            "X",
            "示例课",
            "必修",
            "示例",
            "示例系",
            "",
            "1",
            "90",
            "",
        ],
    ]
    .map(|r| r.map(str::to_owned).to_vec())
    .to_vec();
    (summary, rows)
}

#[test]
fn keeps_official_summary_empty_points_and_repeated_courses() {
    let (mut summary, mut rows) = sample();
    summary.reverse();
    for row in &mut rows {
        row.swap(0, 3);
    }
    let grades = parse((summary, rows)).unwrap();
    assert_eq!(grades.average, 80.);
    assert_eq!(grades.average_text, "80.00");
    assert_eq!(grades.calculated_terms, 7);
    assert_eq!(grades.rank, (1, 2));
    assert_eq!(grades.courses.len(), 2);
    assert_eq!(grades.courses[0].points, Some(160.));
    assert_eq!(grades.courses[1].points, None);
}

#[test]
fn rejects_partial_or_ambiguous_grade_data() {
    for i in 0..11 {
        let (mut summary, mut rows) = sample();
        match i {
            0 => rows.clear(),
            1 => rows[1].clear(),
            2 => rows[0][1] = "成绩".into(),
            3 => summary.push(summary[0].clone()),
            4 => summary[1].1 = "3/2".into(),
            5 => rows[1][9].clear(),
            6 => rows[1][8] = "NaN".into(),
            7 => summary[2].1 = "159".into(),
            8 => summary[3].1 = "3".into(),
            9 => rows[1][9] = "161".into(),
            _ => {
                summary.pop();
            }
        }
        assert!(parse((summary, rows)).is_err());
    }
}
