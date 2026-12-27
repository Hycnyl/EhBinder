// Adapted from Hycnyl/EhViewer-Revived d47ea5ba, app/src/main/rust/src/parser/archive.rs (GPL-3.0-or-later)
use crate::{get_tag_attr, regex, select_first};
use anyhow::{Context, Result};
use serde::Serialize;
use tl::{Parser, VDom};

const ERROR_NEED_HATH_CLIENT: &str =
    "You must have a H@H client assigned to your account to use this feature.";
const ERROR_INSUFFICIENT_FUNDS: &str = "You do not have enough funds to download this archive.";

#[derive(Serialize, Debug)]
#[allow(non_snake_case)]
pub struct Archive {
    pub res: String,
    pub name: String,
    pub size: String,
    pub cost: String,
    pub isHath: bool,
}

pub fn parse_archives(dom: &VDom, parser: &Parser, body: &str) -> Result<Vec<Archive>> {
    let mut archive_list = dom
        .get_element_by_id("db")
        .and_then(|n| select_first(n.get(parser)?.as_tag()?, parser, "div"))
        .context("Failed to parse archives")?
        .children()
        .top()
        .iter()
        .filter_map(|node_handle| {
            let tag = node_handle.get(parser)?.as_tag()?;
            if tag.name() == "div"
                && !get_tag_attr(tag, "style")
                    .unwrap_or("")
                    .replace(" ", "")
                    .to_ascii_lowercase()
                    .contains("color:#cccccc")
            {
                let form = select_first(tag, parser, "form")?;
                let res = form
                    .query_selector(parser, "input")?
                    .find_map(|n| {
                        let node = n.get(parser)?.as_tag()?;
                        (get_tag_attr(node, "name") == Some("dltype")).then_some(node)
                    })
                    .or_else(|| select_first(form, parser, "input"))?;
                let size = select_first(select_first(tag, parser, "p")?, parser, "strong")?;
                let cost = select_first(select_first(tag, parser, "div")?, parser, "strong")?;
                Some(Archive {
                    res: get_tag_attr(res, "value")?.to_string(),
                    name: "".to_string(),
                    size: size.inner_text(parser).to_string(),
                    cost: cost.inner_text(parser).to_string(),
                    isHath: false,
                })
            } else {
                None
            }
        })
        .collect::<Vec<_>>();

    let hath_regex = regex!(
        r#"<p><a href="[^"]*" onclick="return do_hathdl\('([0-9]+|org)'\)">([^<]+)</a></p>\s*<p>([\w. ]+)</p>\s*<p>([\w., !]+)</p>"#
    );
    for cap in hath_regex.captures_iter(body) {
        archive_list.push(Archive {
            res: cap[1].to_string(),
            name: cap[2].to_string(),
            size: cap[3].to_string(),
            cost: cap[4].to_string(),
            isHath: true,
        });
    }

    Ok(archive_list)
}

#[derive(Serialize)]
pub struct Reply {
    pub state: &'static str,
    href: Option<String>,
}

pub fn response(dom: &VDom, parser: &Parser, body: &str) -> Reply {
    let href = dom.get_element_by_id("continue").and_then(|node| {
        let link = select_first(node.get(parser)?.as_tag()?, parser, "a")?;
        let raw = get_tag_attr(link, "href")?;
        if raw.trim().is_empty() {
            return None;
        }
        Some(quick_xml::escape::unescape(raw).ok()?.into_owned())
    });
    let lower = body.to_ascii_lowercase();
    let state = if body.contains(ERROR_NEED_HATH_CLIENT) {
        "NO_CLIENT"
    } else if body.contains(ERROR_INSUFFICIENT_FUNDS) {
        "FUNDS"
    } else if href.is_some() {
        "READY"
    } else if [
        "archive is being prepared",
        "preparing your archive",
        "archive is being generated",
        "archive is currently being prepared",
    ]
    .iter()
    .any(|s| lower.contains(s))
    {
        "PREPARING"
    } else if (lower.contains("h@h") || lower.contains("hath"))
        && [
            "has been queued",
            "has been added",
            "successfully dispatched",
            "has been sent to your",
        ]
        .iter()
        .any(|s| lower.contains(s))
    {
        "DISPATCHED"
    } else {
        "UNKNOWN"
    };
    Reply { state, href }
}
