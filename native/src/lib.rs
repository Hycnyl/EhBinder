// SPDX-License-Identifier: GPL-3.0-or-later
// Parser utilities adapted from Hycnyl/EhViewer-Revived d47ea5ba, app/src/main/rust.
// Only CBOR-encoded public fields are returned. No logging of site responses.
mod archive;
mod home;
mod profile;

use anyhow::{Context, Result, bail};
use jni::{
    JNIEnv,
    objects::{JByteArray, JClass},
    sys::{jbyteArray, jint},
};
use tl::{HTMLTag, Node, NodeHandle, Parser, VDom};

#[macro_export]
macro_rules! regex {
    ($re:literal $(,)?) => {{
        static RE: std::sync::OnceLock<regex_lite::Regex> = std::sync::OnceLock::new();
        RE.get_or_init(|| regex_lite::Regex::new($re).unwrap())
    }};
}

enum EhError {
    NeedLogin,
}
impl std::fmt::Display for EhError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("Sign in")
    }
}
fn get_vdom_first_element_by_class_name<'a>(dom: &'a VDom, name: &str) -> Option<&'a Node<'a>> {
    dom.get_elements_by_class_name(name)
        .next()?
        .get(dom.parser())
}
fn select_first<'a>(tag: &'a HTMLTag, parser: &'a Parser, id: &str) -> Option<&'a HTMLTag<'a>> {
    tag.children()
        .top()
        .iter()
        .filter_map(|node| node.get(parser)?.as_tag())
        .find(|t| t.name() == id)
}
fn get_node_handle_attr<'a>(
    node: &NodeHandle,
    parser: &'a Parser,
    attr: &'a str,
) -> Option<&'a str> {
    get_tag_attr(node.get(parser)?.as_tag()?, attr)
}
fn get_tag_attr<'a>(tag: &'a HTMLTag<'_>, attr: &'a str) -> Option<&'a str> {
    tag.attributes().get(attr)??.try_as_utf8_str()
}

fn parse(kind: i32, bytes: &[u8]) -> Result<Vec<u8>> {
    let body = std::str::from_utf8(bytes)?;
    let dom = tl::parse(body, tl::ParserOptions::default().track_ids())?;
    let p = dom.parser();
    Ok(match kind {
        0 => serde_cbor::to_vec(&archive::parse_archives(&dom, p, body)?)?,
        1 => serde_cbor::to_vec(&archive::response(&dom, p, body))?,
        2 => serde_cbor::to_vec(&home::parse_limit(&dom, p).context("limits")?)?,
        3 => serde_cbor::to_vec(&profile::parse_profile_url(&dom, p)?)?,
        4 => serde_cbor::to_vec(&profile::parse_profile(&dom, p)?)?,
        _ => bail!("unknown parser"),
    })
}

// Using independently sized arrays instead of writing a potentially larger result
// back into a direct buffer also covers short error responses.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_hycnyl_ehbinder_site_NativeParser_parse(
    env: JNIEnv,
    _class: JClass,
    kind: jint,
    input: JByteArray,
) -> jbyteArray {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let bytes = env.convert_byte_array(input).ok()?;
        if bytes.len() > 4_194_304 {
            return None;
        }
        let result = parse(kind, &bytes).ok()?;
        env.byte_array_from_slice(&result)
            .ok()
            .map(|a| a.into_raw())
    }));
    result.ok().flatten().unwrap_or(std::ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn quote_and_hath() {
        let bytes = include_bytes!("../../app/src/test/resources/archives.html");
        let list: Vec<serde_cbor::Value> =
            serde_cbor::from_slice(&parse(0, bytes).unwrap()).unwrap();
        assert_eq!(list.len(), 3);
        assert!(parse(0, b"<html>sign in</html>").is_err());
        assert!(parse(0, &[0xff]).is_err());
    }
    #[test]
    fn no_replay_on_ambiguous_response() {
        for (html, expected) in [
            ("", "UNKNOWN"),
            ("<p>archive is being prepared</p>", "PREPARING"),
            (
                "You do not have enough funds to download this archive.",
                "FUNDS",
            ),
            (
                r#"<div id="continue"><a href="https://example.org/a">Download</a></div>"#,
                "READY",
            ),
        ] {
            let dom = tl::parse(html, tl::ParserOptions::default()).unwrap();
            assert_eq!(archive::response(&dom, dom.parser(), html).state, expected);
        }
    }
}
