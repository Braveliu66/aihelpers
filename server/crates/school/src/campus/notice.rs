use regex::Regex;
use scraper::ElementRef;
use std::sync::LazyLock;

// 只遍历文章的可见文本节点。链接保留名称，绝不读取附件或保存 HTML。
fn collect(el: ElementRef<'_>, out: &mut String) {
    let tag = el.value().name();
    if matches!(
        tag,
        "script"
            | "style"
            | "noscript"
            | "iframe"
            | "object"
            | "template"
            | "svg"
            | "form"
            | "button"
    ) || el.attr("hidden").is_some()
        || el.attr("aria-hidden") == Some("true")
        || el
            .attr("style")
            .is_some_and(|s| s.replace(' ', "").contains("display:none"))
    {
        return;
    }
    let block = matches!(
        tag,
        "div"
            | "p"
            | "li"
            | "tr"
            | "ul"
            | "ol"
            | "section"
            | "blockquote"
            | "pre"
            | "h1"
            | "h2"
            | "h3"
            | "h4"
            | "h5"
            | "h6"
            | "br"
    );
    if block {
        out.push('\n')
    }
    for child in el.children() {
        if let Some(t) = child.value().as_text() {
            out.push_str(t)
        } else if let Some(child) = ElementRef::wrap(child) {
            collect(child, out)
        }
    }
    if block {
        out.push('\n')
    }
    if matches!(tag, "td" | "th") {
        out.push('\t')
    }
}

pub(super) fn public_text(body: ElementRef<'_>) -> Option<String> {
    static PRIVATE: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(
        r"(?i)[a-z0-9._%+-]+@[a-z0-9.-]+\.[a-z]{2,}|(?:\+?86[- ]?)?1[3-9][0-9][- ]?[0-9]{4}[- ]?[0-9]{4}|(?:0[0-9]{2,3}[- ]?)?[0-9]{7,8}|(?:联系人|联系电话|咨询电话|手机号|电子邮箱|微信号|QQ群|QQ号|密码|口令)\s*[:：]\s*[^，。；;\n\t]+"
    ).unwrap()
    });
    let mut out = String::new();
    collect(body, &mut out);
    let normalized = out.replace('\u{a0}', " ");
    let lines = normalized
        .lines()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join("\n");
    if lines.is_empty() {
        return None;
    }
    Some(PRIVATE.replace_all(&lines, "[已隐去]").into_owned())
}
