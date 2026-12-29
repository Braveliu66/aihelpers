use serde_json::json;
use youpu_school::campus::{Channel, Window, jobs, today};

fn term() -> Window {
    Window::new("2026-12-24").unwrap()
}

#[test]
fn employment_public_detail_only_and_precise_end() {
    use youpu_school::campus::{active_until, employment_detail};
    let row = json!({"id":"test","fbsj":"2026-12-17","zpxxmc":"实习","zpjsrq":"2026-12-25"});
    let mut a = jobs(
        Channel::Internship,
        &json!({"isSuccess":true,"module":{"total":1,"data":[row]}}).to_string(),
        &term(),
        1,
    )
    .unwrap()
    .items
    .remove(0);
    assert_eq!(
        active_until(&a.facts).as_deref(),
        Some("2026-12-26 00:00:00")
    );
    assert_eq!(
        active_until(&json!({"eventDate":"2027-01-01","eventTime":"13:00-15:30"})).as_deref(),
        Some("2027-01-01 15:30:00")
    );
    assert!(active_until(&json!({})).is_none());
    let raw=json!({"isSuccess":true,"module":{"zpxx_xq":{"dwmc":"某单位","fbsj":"2026-12-17 ","zpxxmc":"实习","lxr":"private"},"zpxx_zpzw":[{"zwmc":"开发工程师"}],"zwyq":"<p>招聘要求：本科及以上学历，能独立编程</p><p>电话 13800000000</p>"}}).to_string();
    assert!(employment_detail(Channel::Internship, &mut a, &raw).unwrap());
    assert_eq!(a.publisher.as_deref(), Some("某单位"));
    assert_eq!(a.facts["positions"][0], "开发工程师");
    let mut added = a.clone();
    let detail = raw.replace(
        "招聘要求：",
        "学历要求：专科、职业本科</p><p>专业要求：智能建造、工业软件</p><p>招聘要求：",
    );
    assert!(employment_detail(Channel::Internship, &mut added, &detail).unwrap());
    assert_eq!(added.facts["degrees"], json!(["专科", "职业本科"]));
    assert!(added.facts["majors"].to_string().contains("智能建造"));
    assert!(!format!("{a:?}").contains("13800000000"));
    assert!(employment_detail(Channel::Internship, &mut a, "{}").is_err());

    let mut fallback = a.clone();
    fallback.facts = json!({});
    let text = "未分段的详细说明".repeat(50);
    let raw = json!({"isSuccess":true,"module":{"zpxx_xq":{"dwmc":"某单位","fbsj":"2026-12-17","zpxxmc":"实习"},
        "zwyq": format!("<p>{text}</p><script>hidden</script><p>电话：13800000000</p><p>结束</p>"),
        "zpxx_fj":[{"url":"private"}]}}).to_string();
    assert!(employment_detail(Channel::Internship, &mut fallback, &raw).unwrap());
    let body = fallback.body.as_deref().unwrap();
    assert!(body.contains(&text) && body.ends_with("结束"));
    assert!(!body.contains("13800000000") && !body.contains("hidden") && !body.contains("private"));
}

#[test]
fn publication_in_shanghai_controls_inclusion() {
    let w = term();
    assert!(w.contains("2026-05-24").unwrap());
    assert!(!w.contains("2026-05-23 23:59:59").unwrap());
    assert!(w.contains("2026-08-31").unwrap());
    assert!(w.contains("2026-12-24 12:01:00").unwrap());
    assert!(!w.contains("2026-12-25").unwrap());
    assert!(w.contains("2026-02-30").is_err());
    let w = Window::new("2027-01-10").unwrap();
    assert!(w.contains("2027-01-10 23:59:59").unwrap());
    assert!(!w.contains("2027-01-11").unwrap());
    for (today, first, old) in [
        ("2026-12-29", "2026-05-29", "2026-05-28"),
        ("2024-09-30", "2024-02-29", "2024-02-28"),
        ("2025-09-30", "2025-02-28", "2025-02-27"),
        ("2024-10-01", "2024-03-01", "2024-02-29"),
    ] {
        let w = Window::new(today).unwrap();
        assert!(w.contains(first).unwrap());
        assert!(!w.contains(old).unwrap());
    }
}

#[test]
fn current_job_after_old_row_and_no_contacts() {
    let row = json!({"id":"abcd","fbsj":"2026-12-17 14:31:02","zphrq":"2027-01-20","zphjtsj":"16:00-18:00",
        "zphcd":"大学生活动中心","zczphmc":"2027招聘","lxr":"private","lxrsj":"13800000000"});
    let raw = json!({"isSuccess":true,"module":{"total":2,"data":[{"fbsj":"2026-05-23"},row]}})
        .to_string();
    let page = jobs(Channel::Fair, &raw, &term(), 1).unwrap();
    assert_eq!(page.items.len(), 1);
    let item = &page.items[0];
    assert!(item.link.contains("zczphxq?id=YWJjZA=="));
    assert_eq!(item.facts["eventDate"], "2027-01-20");
    assert!(!item.facts.to_string().contains("private"));
    assert!(
        jobs(
            Channel::Startup,
            r#"{"isSuccess":true,"module":{"total":0,"data":[]}}"#,
            &term(),
            1
        )
        .unwrap()
        .items
        .is_empty()
    );
    assert!(jobs(Channel::Job, r#"{"isSuccess":false}"#, &term(), 1).is_err());
}

#[test]
fn confirmed_empty_is_not_an_unrecognized_page() {
    let html = r#"<div class="list_list_wrap"><!-- No Data --></div>"#;
    assert!(
        today(Channel::Disclosure, html, &term(), 1)
            .unwrap()
            .items
            .is_empty()
    );
    assert!(today(Channel::Disclosure, "<form>登录</form>", &term(), 1).is_err());
    assert!(
        today(
            Channel::Disclosure,
            "<div class='list_list_wrap'></div>",
            &term(),
            1
        )
        .is_err()
    );
}

#[test]
fn today_links_details_and_public_fields_only() {
    use youpu_school::campus::detail;
    let raw = r#"<div class="list_list_wrap"><li><span class="news-time2">2026-11-19</span>
        <a href="/2026/1118/c4769a42/page.htm" title="2027年留学项目">短</a></li>
        <ul class="wp_paging clearfix"><li class="pages_count">共1条</li><li class="page_nav"><a href="javascript:void(0)">首页</a></li></ul></div>
        <em class="curr_page">1</em><em class="all_pages">1</em><em class="all_count">1</em>"#;
    let mut item = today(Channel::Abroad, raw, &term(), 1)
        .unwrap()
        .items
        .remove(0);
    assert_eq!(item.key, "42");
    assert_eq!(item.title, "2027年留学项目");
    assert!(today(Channel::Notice, raw, &term(), 1).is_err());
    assert!(
        today(
            Channel::Abroad,
            &raw.replace("/2026/", "https://other.example/2026/"),
            &term(),
            1
        )
        .is_err()
    );
    assert!(today(Channel::Lecture, &raw.replace("4769", "1452"), &term(), 1).is_ok());
    assert!(today(Channel::Notice, &raw.replace("4769", "1024"), &term(), 1).is_ok());
    let mut notice = today(Channel::Notice, &raw.replace("4769", "1024"), &term(), 1)
        .unwrap()
        .items
        .remove(0);
    let long = "正文".repeat(110);
    let html = format!(
        r#"<div class="article_author">来源：学校 发布时间：2026-11-19</div>
       <div class="wp_articlecontent"><p>各学院：</p><p>{long}</p><p>截止日期为12月24日。联系电话：13800000000</p>
       <ul><li>提交材料</li></ul><table><tr><td>地点</td><td>一号楼</td></tr></table>
       <script>secret</script><p>private@example.com</p><p>末尾</p></div>"#
    );
    assert!(detail(&mut notice, &html).unwrap());
    assert!(notice.summary.is_none());
    let body = notice.body.unwrap();
    assert!(body.contains(&long) && body.ends_with("末尾") && body.contains("截止日期为12月24日"));
    assert!(body.contains("提交材料") && body.contains("地点") && body.contains("一号楼"));
    assert!(
        !body.contains("13800000000") && !body.contains("private@") && !body.contains("secret")
    );
    assert!(!detail(&mut item, "仅限校内访问").unwrap());
    let html = r#"<div class="article_author">来源：国际合作处 发布时间：2026-11-19</div>
        <div class="wp_articlecontent"><p>联系电话：13800000000</p><p>报名截止：2026-12-30</p>
        <p>讲座时间：上午九点</p><p>讲座时间：下午三点</p><p>申请条件：本科生</p></div>"#;
    assert!(detail(&mut item, html).unwrap());
    assert_eq!(item.publisher.as_deref(), Some("国际合作处"));
    assert_eq!(item.facts["deadline"][0], "2026-12-30");
    assert_eq!(item.facts["eventTime"].as_array().unwrap().len(), 2);
    assert!(item.body.as_deref().unwrap().contains("申请条件：本科生"));
    assert!(!format!("{item:?}").contains("13800000000"));
}

#[test]
fn job_types_reject_partial_pages_and_limit_fields() {
    let row = json!({"id":"key","fbsj":"2026-09-02 10:00:00","zpxxmc":"2027届招聘",
        "dwmc":"测试单位","bkxlyq":"1","zpjsrq":"2027-02-28","gzddshengmc":"山东",
        "pcdzwyq":"<p>招聘岗位：工程师</p><p>邮箱：private@example.com</p>","lxr":"禁止保存"});
    let mut data = json!({"isSuccess":true,"module":{"total":1,"data":[row]}});
    for c in [Channel::Job, Channel::Internship, Channel::Startup] {
        let page = jobs(c, &data.to_string(), &term(), 1).unwrap();
        let item = &page.items[0];
        assert_eq!(item.facts["deadline"], "2027-02-28");
        assert_eq!(item.facts["positions"][0], "工程师");
        assert_eq!(item.facts["degrees"][0], "本科");
        assert!(!format!("{item:?}").contains("private"));
        assert!(!format!("{item:?}").contains("禁止保存"));
    }
    data["module"]["total"] = json!(2);
    assert!(jobs(Channel::Job, &data.to_string(), &term(), 1).is_err());
}

#[test]
fn missing_template_is_not_a_restriction_and_meeting_links_are_filtered() {
    use youpu_school::campus::detail;
    let mut row = json!({"id":"abc","fbsj":"2026-12-20","zczphmc":"线上招聘","zphcd":"<a href='https://meeting.example/room'>会议</a>"});
    let parse = |r: &serde_json::Value| {
        jobs(
            Channel::Fair,
            &json!({"isSuccess":true,"module":{"total":1,"data":[r]}}).to_string(),
            &term(),
            1,
        )
        .unwrap()
        .items
        .remove(0)
    };
    let mut item = parse(&row);
    assert_eq!(item.facts["meetingUrl"], "https://meeting.example/room");
    row["zphcd"] = json!("https://meeting.example/room?token=private");
    assert!(parse(&row).facts.get("meetingUrl").is_none());
    assert!(detail(&mut item, "<footer>统一身份认证管理</footer>").is_err());
    assert!(detail(&mut item, "<div class='wp_articlecontent'></div>").is_err());
    assert!(
        !detail(
            &mut item,
            "<div class='wp_articlecontent'>仅限校内访问</div>"
        )
        .unwrap()
    );
}
