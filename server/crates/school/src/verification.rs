//! 仅在收到本人明确授权的在读核验请求后，读取新教务个人信息页上的指定字段。
use crate::academic::{self, Result};
use chromiumoxide::Page;
use serde_json::Value;
use sqlx::PgPool;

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
        match data["性别"].as_str() {
            Some("男") => Some("male"),
            Some("女") => Some("female"),
            _ => None,
        },
        data["年级"].as_str(),
        data["学院"].as_str(),
    )
}

async fn collect(db: &PgPool, page: &Page, student: &str, on_profile: bool) -> Result<()> {
    let request:Option<(i64,String)>=sqlx::query_as(
      "SELECT account,request_id::text FROM academic.enrollment_verification
       JOIN academic.verification_subject USING(account,subject)
       WHERE subject=sha256(convert_to('hitwh:'||$1,'UTF8')) AND requested_at > now()-interval '15 minutes'")
       .bind(student).fetch_optional(db).await.map_err(|_| "verification_check")?;
    let Some((account, id)) = request else {
        return Ok(());
    };
    if !on_profile {
        academic::open(page, "个人信息").await?;
    }
    let data = academic::call(
        page,
        "profile",
        Value::Null,
        &["学号", "性别", "学籍状态", "年级", "学院"],
    )
    .await?;
    if data["学号"] != student {
        return Err("identity_mismatch");
    }
    if data["学籍状态"].as_str().is_none_or(str::is_empty) {
        return Err("enrollment_unavailable");
    }
    let (enrolled, gender, grade, college) = fields(&data, student);
    // 写入前重新核对授权版本、时限和绑定。未连接上校方时不得延长既有核验的有效期。
    sqlx::query("UPDATE academic.enrollment_verification v SET requested_at=NULL,checked_at=now(),source='hitwh.jwts.profile',
                 valid_until=now()+interval '180 days',gender=$3,enrolled=$4,grade=$5,college=$6
                 FROM academic.verification_subject s WHERE s.account=v.account AND s.subject=v.subject
                 AND v.account=$1 AND request_id=$2::uuid AND requested_at>now()-interval '15 minutes'")
        .bind(account).bind(id).bind(gender).bind(enrolled).bind(grade).bind(college)
        .execute(db).await.map_err(|_|"verification_store")?;
    Ok(())
}

pub async fn refresh_requested(db: &PgPool, page: &Page, student: &str, on_profile: bool) -> bool {
    // 核验与学校登录、课表和交友资格无关。
    if let Err(reason) = collect(db, page, student, on_profile).await {
        eprintln!("ENROLLMENT {reason}");
        return false;
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn missing_status_is_not_evidence_of_enrollment() {
        let row = serde_json::json!({"学号":"fixture","性别":"女"});
        assert_eq!(fields(&row, "fixture"), (false, None, None, None));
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
