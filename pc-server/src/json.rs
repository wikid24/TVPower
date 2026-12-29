//! Minimal zero-dependency JSON string escaping shared across platform modules.

/// Escapes a Rust string for safe embedding inside a JSON string literal (without surrounding quotes),
/// stripping ASCII control characters below `0x20` other than `\n`, `\r`, and `\t`.
pub fn escape_json(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for ch in s.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => {}
            c => out.push(c),
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn escapes_quotes_backslashes_and_control_chars() {
        assert_eq!(
            escape_json("a\"b\\c\nd\re\tf\x00g\x1Fh"),
            "a\\\"b\\\\c\\nd\\re\\tfgh"
        );
    }
}
