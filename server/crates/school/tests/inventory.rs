use youpu_school::inventory::{is_query, sections};

#[test]
fn only_confirmed_sections_are_part_of_the_walk() {
    assert_eq!(sections("个人成绩"), ["期中成绩查询", "期末成绩查询"]);
    assert_eq!(sections("个人课表查询"), ["学生总课表", "学生周课表"]);
    assert!(sections("学生评教").is_empty());
    assert!(sections("未知查询").is_empty());
}

#[test]
fn only_reviewed_menu_pairs_can_be_opened() {
    assert!(is_query("个人中心", "个人信息"));
    assert!(is_query("成绩管理", "个人成绩"));
    for (group, label) in [
        ("个人中心", "修改密码"),
        ("学生选课", "英语"),
        ("学生事务", "报名信息确认"),
        ("创新创业", "项目申报"),
        ("成绩管理", "成绩类申请"),
        ("学生事务", "未知查询"),
        ("未知", "个人成绩"),
    ] {
        assert!(!is_query(group, label));
    }
}
