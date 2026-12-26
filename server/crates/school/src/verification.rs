//! 校园门户学籍报表。本人资料和交友核验复用已核实学号的浏览器会话，按用途限制字段。
use crate::academic::Result;
use chromiumoxide::{Browser, Page, cdp::js_protocol::runtime::EvaluateParams};
use serde_json::Value;
use sqlx::PgPool;
use tokio::time::{Duration, sleep, timeout};

const HOME: &str = "https://i.hitwh.edu.cn/mhsy/index";
const ICON: &str = r#"(() => {
  if (location.origin !== 'https://i.hitwh.edu.cn') return null;
  const icons = [...document.querySelectorAll('p')].filter(p => p.innerText.trim()==='个人中心' && p.getClientRects().length)
    .map(p => p.nextElementSibling).filter(a => a?.matches('a') && a.querySelector('img') &&
      a.origin===location.origin && !a.username && !a.password);
  return icons.length===1 ? icons[0].href : null;
})()"#;
const ENROLLMENT: &str = r#"(() => {
  if (location.origin !== 'https://i.hitwh.edu.cn') return false;
  const links = [...document.querySelectorAll('body *')].filter(el => el.innerText?.trim()==='学籍信息' &&
    el.getClientRects().length && ![...el.children].some(child=>child.innerText?.trim()==='学籍信息'));
  if (links.length!==1) return false;
  links[0].click();
  return true;
})()"#;

async fn read_report(page: &Page, script: &str) -> Result<Value> {
    let pause = Duration::from_millis(100);
    let url = loop {
        if let Ok(value) = page.evaluate(ICON).await
            && let Ok(url) = value.into_value::<String>()
            && url.starts_with("https://i.hitwh.edu.cn/")
        {
            break url;
        }
        sleep(pause).await;
    };
    page.goto(url).await.map_err(|_| "profile_unavailable")?;
    loop {
        if let Ok(value) = page.evaluate(ENROLLMENT).await
            && value.into_value::<bool>().unwrap_or(false)
        {
            break;
        }
        sleep(pause).await;
    }
    let mut ticks = crate::entry::page_checks();
    loop {
        ticks.tick().await;
        if !page
            .url()
            .await
            .ok()
            .flatten()
            .is_some_and(|u| u.starts_with("https://i.hitwh.edu.cn/"))
        {
            return Err("profile_origin");
        }
        let mut report = None;
        for id in page.frames().await.map_err(|_| "report_unavailable")? {
            if page
                .frame_url(id.clone())
                .await
                .ok()
                .flatten()
                .is_some_and(|u| u.starts_with("https://fanruan.hitwh.edu.cn/"))
            {
                if report.is_some() {
                    return Err("ambiguous_report");
                }
                report = Some(id);
            }
        }
        let Some(id) = report else { continue };
        let Some(context) = page.frame_execution_context(id).await.ok().flatten() else {
            continue;
        };
        let mut request = EvaluateParams::new(script);
        request.context_id = Some(context);
        if let Ok(v) = page.evaluate_expression(request).await
            && let Ok(data) = v.into_value::<Value>()
            && data.is_object()
        {
            return Ok(data);
        }
    }
}

fn gender_of(data: &Value, student: &str) -> Option<&'static str> {
    if data["学号"] != student {
        return None;
    }
    match data["性别"].as_str() {
        Some("男") => Some("男"),
        Some("女") => Some("女"),
        _ => None,
    }
}

fn fields<'a>(
    data: &'a Value,
    student: &str,
) -> (bool, Option<&'static str>, Option<&'a str>, Option<&'a str>) {
    if data["学号"] != student
        || !matches!(
            data["学籍状态"].as_str(),
            Some("在读" | "在校" | "在籍在读" | "在校生" | "正常在读")
        )
    {
        return (false, None, None, None);
    }
    (
        true,
        gender_of(data, student).map(|gender| if gender == "男" { "male" } else { "female" }),
        data["年级"].as_str(),
        data["学院"].as_str(),
    )
}

const REPORT: &str = include_str!("enrollment.js");

async fn report(browser: &Browser, script: &str) -> Result<Value> {
    let page = browser
        .new_page(HOME)
        .await
        .map_err(|_| "profile_unavailable")?;
    let data = timeout(Duration::from_secs(15), read_report(&page, script)).await;
    let _ = page.close().await;
    data.map_err(|_| "report_timeout")?
}

// 独立核对门户学号，不触发交友核验，不采集其余学籍字段。后台标签不抢走应用菜单焦点。
pub(crate) async fn portal_identity(browser: &Browser, student: &str) -> Result<()> {
    use chromiumoxide::cdp::browser_protocol::target::CreateTargetParams;
    let mut target = CreateTargetParams::new(HOME);
    target.background = Some(true);
    let check = async {
        let page = browser
            .new_page(target)
            .await
            .map_err(|_| "profile_unavailable")?;
        let script = REPORT.replace("/*identity*/false", "true");
        let result = read_report(&page, &script).await;
        let _ = page.close().await;
        if result?["学号"] != student {
            return Err("identity_mismatch");
        }
        Ok(())
    };
    timeout(Duration::from_secs(15), check)
        .await
        .map_err(|_| "report_timeout")?
}

async fn collect(db: &PgPool, browser: &Browser, student: &str) -> Result<()> {
    let request:Option<(i64,String)>=sqlx::query_as(
      "SELECT account,request_id::text FROM academic.enrollment_verification
       JOIN academic.verification_subject USING(account,subject)
       WHERE subject=sha256(convert_to('hitwh:'||$1,'UTF8')) AND requested_at > now()-interval '15 minutes'")
       .bind(student).fetch_optional(db).await.map_err(|_| "verification_check")?;
    let Some((account, id)) = request else {
        return Ok(());
    };
    let data = report(browser, REPORT).await?;
    let (enrolled, gender, grade, college) = fields(&data, student);
    // 写入前重新核对授权版本、时限和绑定。未连接上校方时不得延长既有核验的有效期。
    sqlx::query("UPDATE academic.enrollment_verification v SET requested_at=NULL,checked_at=now(),
                 valid_until=now()+interval '180 days',gender=$3,enrolled=$4,grade=$5,college=$6
                 FROM academic.verification_subject s WHERE s.account=v.account AND s.subject=v.subject
                 AND v.account=$1 AND request_id=$2::uuid AND requested_at>now()-interval '15 minutes'")
        .bind(account).bind(id).bind(gender).bind(enrolled).bind(grade).bind(college)
        .execute(db).await.map_err(|_|"verification_store")?;
    Ok(())
}

pub async fn refresh_requested(db: &PgPool, browser: &Browser, student: &str) -> bool {
    // 核验失败不阻塞课表，通知手机流程关窗后清理本次 Cookie。
    if let Err(reason) = collect(db, browser, student).await {
        eprintln!("ENROLLMENT {reason}");
        return false;
    }
    true
}

// 仅在个人信息页未提供性别时补读，交友核验的授权、状态和结果均不参与。
pub async fn profile_gender(browser: &Browser, student: &str) -> Option<&'static str> {
    let script = REPORT.replace("/*profile*/false", "true");
    let data = report(browser, &script).await.ok()?;
    gender_of(&data, student)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn profile_gender_only_needs_matching_student_and_gender() {
        let row = serde_json::json!({"学号":"fixture","性别":"女"});
        assert_eq!(gender_of(&row, "fixture"), Some("女"));
        assert_eq!(gender_of(&row, "other"), None);
        assert!(REPORT.contains("/*profile*/false"));
    }
    #[test]
    fn exact_student_active_and_gender_only() {
        let mut row = serde_json::json!({"学号":"fixture","学籍状态":"在读","性别":"女","学院":"示例学院","年级":"2026"});
        assert_eq!(
            fields(&row, "fixture"),
            (true, Some("female"), Some("2026"), Some("示例学院"))
        );
        assert_eq!(fields(&row, "other"), (false, None, None, None));
        row["性别"] = "未知".into();
        assert!(fields(&row, "fixture").1.is_none());
        row["性别"] = "男".into();
        assert_eq!(fields(&row, "fixture").1, Some("male"));
        row["学籍状态"] = "休学".into();
        assert_eq!(fields(&row, "fixture"), (false, None, None, None));
    }
}
