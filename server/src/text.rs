//! Phase 109: 사용자 텍스트 입력 정규화·제어 문자 검사 (모든 요청 검증 헬퍼가 공유).
//!
//! - [`normalize_text`]: 보이지 않는 형식 문자(폭 없는 공백·BOM·방향 제어 등) 제거 → NFC → 앞뒤 공백 제거.
//!   macOS·iOS 에서 붙여 넣은 NFD 한글도 NFC 로 저장되어 중복 검사·검색·길이 제한이 같은 값을 본다.
//! - [`line_rule`] / [`multiline_rule`]: 한 줄 필드는 제어 문자(`char::is_control`) 전부, 여러 줄 필드
//!   (메모·의견 본문)는 줄바꿈(`\n`)·탭(`\t`) 외 제어 문자를 `string_pattern_mismatch` 로 거절한다.
//! - [`strip_controls`]: 진단 기록처럼 거절하지 않고 지우는 쪽이 나은 입력용.
//!
//! 이미 저장된 행은 바꾸지 않는다(마이그레이션 없음). 비교가 필요한 곳은 [`fold_key`] 로 양쪽을 맞춘다.

use unicode_normalization::UnicodeNormalization;

/// 한 줄 필드 제어 문자 거절 메시지 (`char::is_control` = Unicode `Cc`).
pub const LINE_PATTERN_MSG: &str = "String should match pattern '^[^\\x00-\\x1F\\x7F-\\x9F]*$'";
/// 여러 줄 필드 제어 문자 거절 메시지 (`\t`·`\n` 허용).
pub const MULTILINE_PATTERN_MSG: &str =
    "String should match pattern '^[^\\x00-\\x08\\x0B-\\x1F\\x7F-\\x9F]*$'";

/// 단일 필드 검증 오류 (Pydantic `type`, `msg`).
pub type TextError = (&'static str, String);

/// 지워도 보이는 글자가 달라지지 않는 형식 문자(`Cf` 일부): 폭 없는 공백(U+200B),
/// 방향 표시(U+200E·U+200F), 방향 제어(U+202A~U+202E, U+2066~U+2069), 단어 결합자 등(U+2060~U+2064),
/// 폐기된 형식 문자(U+206A~U+206F), BOM(U+FEFF), 소프트 하이픈(U+00AD), 몽골 모음 구분자(U+180E).
pub fn is_invisible_format(c: char) -> bool {
    matches!(
        c,
        '\u{00AD}'
            | '\u{180E}'
            | '\u{200B}'
            | '\u{200E}'..='\u{200F}'
            | '\u{202A}'..='\u{202E}'
            | '\u{2060}'..='\u{2064}'
            | '\u{2066}'..='\u{206F}'
            | '\u{FEFF}'
    )
}

/// 형식 문자 제거 + NFC (앞뒤 공백은 그대로). 형식 문자를 먼저 지워야 그 사이에 끼었던 결합 문자도
/// 올바르게 합쳐진다.
pub fn normalize_untrimmed(s: &str) -> String {
    let needs_strip = s.chars().any(is_invisible_format);
    if !needs_strip && s.is_ascii() {
        return s.to_string();
    }
    if needs_strip {
        s.chars()
            .filter(|c| !is_invisible_format(*c))
            .collect::<String>()
            .nfc()
            .collect()
    } else {
        s.nfc().collect()
    }
}

/// 이모지 결합에 쓰이는 결합자(ZWNJ U+200C·ZWJ U+200D). 지우면 가족 이모지 같은 묶음이 갈라지므로
/// 남기되, 이것만으로 된 값은 빈 값으로 본다 (Phase 109 보완).
fn is_joiner(c: char) -> bool {
    matches!(c, '\u{200C}' | '\u{200D}')
}

/// 사용자 텍스트 공통 정규화: 형식 문자 제거 → NFC → 앞뒤 공백 제거. 결합자만 남으면 빈 값.
pub fn normalize_text(s: &str) -> String {
    let n = normalize_untrimmed(s);
    let t = n.trim();
    if t.chars().all(|c| is_joiner(c) || c.is_whitespace()) {
        return String::new();
    }
    if t.len() == n.len() { n } else { t.to_string() }
}

/// 중복 비교 키: 정규화 후 소문자 (이미 저장된 정규화 전 값과도 비교할 수 있게 양쪽에 적용한다).
pub fn fold_key(s: &str) -> String {
    normalize_text(s).to_lowercase()
}

fn nul_error() -> TextError {
    (
        crate::extract::NUL_ERROR_TYPE,
        crate::extract::NUL_ERROR_MSG.to_string(),
    )
}

/// 한 줄 필드: 제어 문자가 있으면 `string_pattern_mismatch` (NUL 은 Phase 91 메시지 그대로).
pub fn line_rule(s: &str) -> Result<(), TextError> {
    if s.contains('\0') {
        return Err(nul_error());
    }
    if s.chars().any(char::is_control) {
        return Err((crate::extract::NUL_ERROR_TYPE, LINE_PATTERN_MSG.to_string()));
    }
    Ok(())
}

/// 여러 줄 필드: `\n`·`\t` 외 제어 문자가 있으면 `string_pattern_mismatch`.
pub fn multiline_rule(s: &str) -> Result<(), TextError> {
    if s.contains('\0') {
        return Err(nul_error());
    }
    if s.chars().any(|c| c.is_control() && c != '\n' && c != '\t') {
        return Err((
            crate::extract::NUL_ERROR_TYPE,
            MULTILINE_PATTERN_MSG.to_string(),
        ));
    }
    Ok(())
}

/// 제어 문자를 지운다 (`keep_newlines` 면 `\n`·`\t` 은 남김). 진단 기록용 — 거절하지 않는다.
pub fn strip_controls(s: &str, keep_newlines: bool) -> String {
    s.chars()
        .filter(|c| !c.is_control() || (keep_newlines && (*c == '\n' || *c == '\t')))
        .collect()
}

/// Phase 116: AI 가 만든 한 줄 값(부족 재료 이름 등)용. 사용자 입력이 아니므로 줄바꿈·탭 같은 제어 문자를
/// 거절하지 않고 공백 하나로 바꾼다. 바꾼 자리 주변 공백은 한 칸으로 줄인다(앞뒤 공백은 이후
/// [`normalize_text`] 가 지움). 제어 문자가 없으면 그대로 돌려준다.
pub fn sanitize_generated_line(s: &str) -> String {
    if !s.chars().any(char::is_control) {
        return s.to_string();
    }
    let mut out = String::with_capacity(s.len());
    let mut last_space = false;
    for c in s.chars() {
        let c = if c.is_control() { ' ' } else { c };
        if c.is_whitespace() {
            if !last_space {
                out.push(' ');
            }
            last_space = true;
        } else {
            out.push(c);
            last_space = false;
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nfc_and_invisible() {
        let nfd = "\u{110B}\u{116E}\u{110B}\u{1172}"; // 우유 (NFD)
        assert_eq!(normalize_text(nfd), "우유");
        assert_eq!(normalize_text(" \u{200B}우유\u{FEFF} "), "우유");
        assert_eq!(normalize_text("\u{200B}\u{200D}\u{2060}"), "");
        assert_eq!(normalize_text("\u{202E}abc\u{2069}"), "abc");
        // 형식 문자 사이에 낀 결합 문자도 합쳐진다
        assert_eq!(normalize_text("e\u{200B}\u{0301}"), "\u{00E9}");
        assert_eq!(normalize_text("plain"), "plain");
        assert_eq!(fold_key(" Snack "), "snack");
        // 이모지 결합자는 남기고(가족 이모지), 결합자만 있으면 빈 값
        let family = "\u{1F468}\u{200D}\u{1F469}\u{200D}\u{1F467}";
        assert_eq!(normalize_text(family), family);
        assert_eq!(normalize_text("\u{200D}\u{200C} "), "");
    }

    #[test]
    fn sanitize_generated_line_replaces_controls() {
        assert_eq!(sanitize_generated_line("대파\n"), "대파 ");
        assert_eq!(sanitize_generated_line("두부\t\t(부침용)"), "두부 (부침용)");
        assert_eq!(sanitize_generated_line("a\r\n \u{0}b"), "a b");
        assert_eq!(sanitize_generated_line("우유  1L"), "우유  1L");
        assert!(line_rule(&normalize_text(&sanitize_generated_line("\n양파\u{85}"))).is_ok());
    }

    #[test]
    fn control_rules() {
        assert!(line_rule("우유 1L").is_ok());
        assert!(line_rule("우\n유").is_err());
        assert!(line_rule("a\tb").is_err());
        assert!(line_rule("a\u{0085}b").is_err());
        assert!(multiline_rule("첫 줄\n둘째\t줄").is_ok());
        assert!(multiline_rule("a\rb").is_err());
        assert!(multiline_rule("a\u{1B}b").is_err());
        assert_eq!(
            line_rule("a\0").unwrap_err().1,
            crate::extract::NUL_ERROR_MSG
        );
        assert_eq!(strip_controls("a\u{1B}b\nc\r", true), "ab\nc");
        assert_eq!(strip_controls("a\nb", false), "ab");
    }
}
