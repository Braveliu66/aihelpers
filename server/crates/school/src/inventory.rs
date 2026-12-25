//! 学生端只读盘点。逐个打开已确认的栏目，不填表、不打开个人明细。
use chromiumoxide::Page;
use chromiumoxide::cdp::browser_protocol::page::{
    DialogType, EventJavascriptDialogOpening, HandleJavaScriptDialogParams,
};
use futures_util::StreamExt;
use std::time::Duration;

pub fn is_query(group: &str, label: &str) -> bool {
    matches!(
        (group, label),
        ("培养方案", "培养方案查询" | "执行教学计划查询")
            | ("个人中心", "个人信息")
            | (
                "公共信息",
                "使用须知" | "校历查询" | "空教室查询" | "系统消息"
            )
            | ("学生选课", "个人课表查询" | "班级推荐课表查询")
            | ("考试管理", "考试详细查询")
            | (
                "成绩管理",
                "个人成绩" | "四六级成绩" | "学情预警" | "学习进度" | "学分绩查询"
            )
            | ("教学评价", "评价反馈结果")
            | ("交流交换", "交流交换项目")
            | ("创新创业", "参与项目查询" | "创新学分")
    )
}

type Menu = Vec<(String, Vec<(String, bool)>)>;
pub fn sections(name: &str) -> &'static [&'static str] {
    match name {
        "个人成绩" => &["期中成绩查询", "期末成绩查询"],
        "个人课表查询" => &["学生总课表", "学生周课表"],
        "班级推荐课表查询" => &["班级推荐课表", "其他班级课表"],
        "培养方案查询" => &["模块课程", "毕业学分要求", "双学位(辅修)课程要求"],
        "执行教学计划查询" => &[
            "模块课程",
            "毕业学分要求",
            "双学位(辅修)课程要求",
            "方案备注信息",
        ],
        "交流交换项目" => &[
            "境内项目",
            "境外项目",
            "自行联系项目",
            "境外（院系）项目",
            "已申报项目",
        ],
        _ => &[],
    }
}

pub async fn inspect(page: &Page) -> Result<(), &'static str> {
    page.bring_to_front()
        .await
        .map_err(|_| "inventory_tab_closed")?;
    let mut dialogs = page
        .event_listener::<EventJavascriptDialogOpening>()
        .await
        .map_err(|_| "dialog_listener_failed")?;
    let menu=page.evaluate(r#"(() => {
        if (!['http://jwts.hitwh.edu.cn','https://jwts.hitwh.edu.cn'].includes(location.origin))return null;
        const root=[...document.links].find(e=>e.innerText.trim()==='学分绩查询').closest('span').parentElement;
        const safe=e=>{const s=e?.textContent.replace(/\s/g,'')||'';return /^[\u4e00-\u9fa5A-Za-z（）()、/·-]{2,32}$/.test(s)?s:'?'};
        const frame=document.querySelector('iframe');
        return [...root.children].map(group=>[safe(group.firstElementChild),[...group.querySelectorAll('a')].map(e=>[safe(e),e.target===frame.name&&e.origin===location.origin&&!e.onclick])])
    })()"#).await.map_err(|_|"layout_changed")?.into_value::<Menu>().map_err(|_|"menu_changed")?;
    println!(
        "MENU groups={} entries={}",
        menu.len(),
        menu.iter().map(|(_, items)| items.len()).sum::<usize>()
    );
    let mut gap = crate::RequestGap::new(Duration::from_millis(1200));
    for (group, items) in menu {
        for (name, local) in items {
            if !local || !is_query(&group, &name) {
                continue;
            }
            for section in std::iter::once("").chain(sections(&name).iter().copied()) {
                let script = include_str!("inventory.js")
                    .replace("__GROUP__", &group)
                    .replace("__SECTION__", section)
                    .replace("__LABEL__", &name);
                println!("INSPECT {group} {name} {section}");
                gap.before_request().await;
                let eval = page.evaluate(script);
                tokio::pin!(eval);
                let output = loop {
                    tokio::select! {
                        r=&mut eval=>break r.map_err(|_| "inventory_navigation_failed")?.into_value::<String>().map_err(|_|"inventory_shape_failed")?,
                        notice=dialogs.next()=>{
                            let alert=notice.ok_or("dialog_closed")?;
                            if alert.r#type!=DialogType::Alert{return Err("manual_dialog")}
                            let accept=crate::academic::unavailable(&alert.message) && (alert.url.starts_with("http://jwts.hitwh.edu.cn/") || alert.url.starts_with("https://jwts.hitwh.edu.cn/"));
                            page.execute(HandleJavaScriptDialogParams::new(accept)).await.map_err(|_|"alert_unhandled")?;
                            println!("ALERT_DISMISSED");
                        }
                    }
                };
                println!("{group} {name} {section} {output}");
                if matches!(
                    output.as_str(),
                    "auth_required" | "unknown_origin" | "timeout"
                ) {
                    return Err("inventory_interrupted");
                }
            }
        }
    }
    Ok(())
}
