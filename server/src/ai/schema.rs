//! `app/schemas/menu_recommendation.py` 포팅.
//!
//! LLM 구조화 출력(`MenuRecommendationAgentOutput`)과 요청 본문은 Pydantic v2 의 lax 검증을
//! 흉내 내기 위해 `serde_json::Value` 에서 직접 파싱한다 (`from_value`).
//! 직렬화(`Serialize`)는 Pydantic 필드 선언 순서와 동일하다.

use std::sync::LazyLock;

use chrono::{DateTime, Utc};
use regex::Regex;
use rust_decimal::Decimal;
use serde::Serialize;
use serde_json::{Map, Value, json};

use crate::error::AppError;

pub const MAX_SELECTED_ITEM_IDS: usize = 30;
pub const PROVIDER_PREFERENCES: [&str; 4] =
    ["auto", "openai_bulk", "gemini_free", "balanced_premium"];
pub const ITEM_CATEGORIES: [&str; 7] = [
    "FRESH",
    "MEAT_FISH",
    "DAIRY",
    "PROCESSED",
    "BEVERAGE",
    "SAUCE",
    "ETC",
];
/// Phase 261: 동네 기능을 없앴다. 결과·응답·활동 기록의 `resolved_region` 에 언제나 넣는 값.
///
/// 예전 앱은 이 칸을 화면 머리말에 그대로 쓰고(`OO님이 받은 추천 · {resolved_region}`) DTO 에서 필수
/// 문자열이라, 칸을 없애거나 빈 글로 두면 예전 앱이 깨지거나 머리말 끝에 `·` 만 남는다. 그래서 가구 지역이
/// 없을 때 쓰던 값을 그대로 둔다(워커 `NEUTRAL_REGION`). 새 앱은 이 칸을 보여 주지 않는다.
pub const NEUTRAL_REGION: &str = "대한민국";

pub const PRICE_CHANNELS: [&str; 3] = ["NEARBY_MART", "CONVENIENCE_STORE", "ONLINE_SHOPPING"];

pub static YOUTUBE_VIDEO_ID_RE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"^[A-Za-z0-9_-]{11}$").unwrap());

// ---------------------------------------------------------------------------
// Pydantic-like lax coercion helpers
// ---------------------------------------------------------------------------

pub(crate) type VResult<T> = Result<T, String>;

fn type_name(v: &Value) -> &'static str {
    match v {
        Value::Null => "None",
        Value::Bool(_) => "bool",
        Value::Number(n) if n.is_f64() => "float",
        Value::Number(_) => "int",
        Value::String(_) => "str",
        Value::Array(_) => "list",
        Value::Object(_) => "dict",
    }
}

pub(crate) fn lax_int(v: &Value) -> VResult<i64> {
    match v {
        Value::Bool(b) => Ok(*b as i64),
        Value::Number(n) => {
            if let Some(i) = n.as_i64() {
                Ok(i)
            } else if let Some(f) = n.as_f64() {
                if f.fract() == 0.0 && f.is_finite() && f.abs() < 9.2e18 {
                    Ok(f as i64)
                } else {
                    Err(
                        "Input should be a valid integer, got a number with a fractional part"
                            .into(),
                    )
                }
            } else {
                Err("Input should be a valid integer".into())
            }
        }
        Value::String(s) => s.trim().parse::<i64>().map_err(|_| {
            "Input should be a valid integer, unable to parse string as an integer".into()
        }),
        other => Err(format!(
            "Input should be a valid integer (got {})",
            type_name(other)
        )),
    }
}

pub(crate) fn lax_float(v: &Value) -> VResult<f64> {
    match v {
        Value::Bool(b) => Ok(if *b { 1.0 } else { 0.0 }),
        Value::Number(n) => n
            .as_f64()
            .ok_or_else(|| "Input should be a valid number".into()),
        Value::String(s) => s.trim().parse::<f64>().map_err(|_| {
            "Input should be a valid number, unable to parse string as a number".into()
        }),
        other => Err(format!(
            "Input should be a valid number (got {})",
            type_name(other)
        )),
    }
}

pub(crate) fn lax_bool(v: &Value) -> VResult<bool> {
    match v {
        Value::Bool(b) => Ok(*b),
        Value::Number(n) => match n.as_i64() {
            Some(0) => Ok(false),
            Some(1) => Ok(true),
            _ => Err("Input should be a valid boolean, unable to interpret input".into()),
        },
        Value::String(s) => match s.trim().to_ascii_lowercase().as_str() {
            "0" | "off" | "f" | "false" | "n" | "no" => Ok(false),
            "1" | "on" | "t" | "true" | "y" | "yes" => Ok(true),
            _ => Err("Input should be a valid boolean, unable to interpret input".into()),
        },
        _ => Err("Input should be a valid boolean".into()),
    }
}

fn strict_str(v: &Value) -> VResult<String> {
    match v {
        Value::String(s) => Ok(s.clone()),
        other => Err(format!(
            "Input should be a valid string (got {})",
            type_name(other)
        )),
    }
}

fn check_len(s: &str, min: usize, max: usize) -> VResult<()> {
    let n = s.chars().count();
    if n < min {
        return Err(format!("String should have at least {min} character"));
    }
    if n > max {
        return Err(format!("String should have at most {max} characters"));
    }
    Ok(())
}

fn prefixed<T>(field: &str, r: VResult<T>) -> VResult<T> {
    r.map_err(|e| format!("{field}: {e}"))
}

/// 객체 필드 조회 헬퍼 (없으면 None).
struct Obj<'a>(&'a Map<String, Value>);

impl<'a> Obj<'a> {
    fn new(v: &'a Value, what: &str) -> VResult<Self> {
        match v {
            Value::Object(m) => Ok(Obj(m)),
            other => Err(format!(
                "{what}: Input should be a valid dictionary or instance (got {})",
                type_name(other)
            )),
        }
    }
    fn get(&self, k: &str) -> Option<&'a Value> {
        self.0.get(k)
    }

    fn req_str(&self, k: &str, min: usize, max: usize) -> VResult<String> {
        let v = self.get(k).ok_or_else(|| format!("{k}: Field required"))?;
        let s = prefixed(k, strict_str(v))?;
        prefixed(k, check_len(&s, min, max))?;
        Ok(s)
    }
    fn str_default(&self, k: &str, default: &str, max: usize) -> VResult<String> {
        match self.get(k) {
            None => Ok(default.to_string()),
            Some(v) => {
                let s = prefixed(k, strict_str(v))?;
                prefixed(k, check_len(&s, 0, max))?;
                Ok(s)
            }
        }
    }
    fn opt_str(&self, k: &str, max: usize) -> VResult<Option<String>> {
        match self.get(k) {
            None | Some(Value::Null) => Ok(None),
            Some(v) => {
                let s = prefixed(k, strict_str(v))?;
                prefixed(k, check_len(&s, 0, max))?;
                Ok(Some(s))
            }
        }
    }
    fn opt_int(&self, k: &str, min: Option<i64>, max: Option<i64>) -> VResult<Option<i64>> {
        match self.get(k) {
            None | Some(Value::Null) => Ok(None),
            Some(v) => {
                let i = prefixed(k, lax_int(v))?;
                if min.is_some_and(|m| i < m) {
                    return Err(format!(
                        "{k}: Input should be greater than or equal to {}",
                        min.unwrap()
                    ));
                }
                if max.is_some_and(|m| i > m) {
                    return Err(format!(
                        "{k}: Input should be less than or equal to {}",
                        max.unwrap()
                    ));
                }
                Ok(Some(i))
            }
        }
    }
    // Phase 223: LLM 출력의 사소한 범위 초과가 결과 전체를 무효로 만들지 않게 하는 너그러운 읽기.
    /// 필수 문자열: `max` 글자를 넘으면 앞뒤 공백을 지우고 자른다. 없거나 비면 여전히 오류.
    /// (한도 안의 값은 저장된 결과를 다시 읽을 때와 같도록 손대지 않는다.)
    fn req_str_lenient(&self, k: &str, max: usize) -> VResult<String> {
        let v = self.get(k).ok_or_else(|| format!("{k}: Field required"))?;
        let mut s = prefixed(k, strict_str(v))?;
        if s.chars().count() > max {
            s = truncate_chars(s.trim(), max);
        }
        prefixed(k, check_len(&s, 1, max))?;
        Ok(s)
    }
    /// 기본값 있는 문자열: `max` 글자를 넘으면 앞뒤 공백을 지우고 자른다.
    fn str_default_lenient(&self, k: &str, default: &str, max: usize) -> VResult<String> {
        match self.get(k) {
            None => Ok(default.to_string()),
            Some(v) => {
                let s = prefixed(k, strict_str(v))?;
                if s.chars().count() <= max {
                    Ok(s)
                } else {
                    Ok(truncate_chars(s.trim(), max))
                }
            }
        }
    }
    /// 선택 문자열(URL): 앞뒤 공백을 지워도 `max` 글자를 넘으면 없음(자른 URL 은 쓸 수 없다).
    fn opt_str_or_none(&self, k: &str, max: usize) -> VResult<Option<String>> {
        match self.get(k) {
            None | Some(Value::Null) => Ok(None),
            Some(v) => {
                let s = prefixed(k, strict_str(v))?;
                if s.chars().count() <= max {
                    return Ok(Some(s));
                }
                let t = s.trim();
                Ok((t.chars().count() <= max).then(|| t.to_string()))
            }
        }
    }
    /// 선택 정수: 정수가 아니거나 범위를 벗어나면 없음.
    fn opt_int_or_none(&self, k: &str, min: i64, max: i64) -> Option<i64> {
        // Phase 225: 참·거짓은 숫자로 보지 않는다(`true` 가 1분이 되지 않게 — 워커와 같은 규칙)
        self.get(k)
            .filter(|v| !v.is_boolean())
            .and_then(|v| lax_int(v).ok())
            .filter(|i| (min..=max).contains(i))
    }
    /// 가격 후보 목록: 가게 이름이나 가격 표시가 없거나 빈 후보는 버리고 나머지만 검증한다.
    fn price_options(&self, k: &str) -> VResult<Vec<PriceOption>> {
        let blank = |v: &Value, field: &str| match v.get(field) {
            None | Some(Value::Null) => true,
            Some(Value::String(s)) => s.trim().is_empty(),
            Some(_) => false,
        };
        match self.get(k) {
            None => Ok(Vec::new()),
            Some(Value::Array(a)) => a
                .iter()
                .enumerate()
                .filter(|(_, v)| {
                    !(v.is_object() && (blank(v, "store_name") || blank(v, "price_display")))
                })
                .map(|(i, v)| PriceOption::from_value(v).map_err(|e| format!("{k}.{i}: {e}")))
                .collect(),
            Some(other) => Err(format!(
                "{k}: Input should be a valid list (got {})",
                type_name(other)
            )),
        }
    }
    fn opt_float(&self, k: &str) -> VResult<Option<f64>> {
        match self.get(k) {
            None | Some(Value::Null) => Ok(None),
            Some(v) => Ok(Some(prefixed(k, lax_float(v))?)),
        }
    }
    fn bool_default(&self, k: &str, default: bool) -> VResult<bool> {
        match self.get(k) {
            None => Ok(default),
            Some(v) => prefixed(k, lax_bool(v)),
        }
    }
    fn list<T>(&self, k: &str, f: impl Fn(&Value) -> VResult<T>) -> VResult<Vec<T>> {
        match self.get(k) {
            None => Ok(Vec::new()),
            Some(Value::Array(a)) => a
                .iter()
                .enumerate()
                .map(|(i, v)| f(v).map_err(|e| format!("{k}.{i}: {e}")))
                .collect(),
            Some(other) => Err(format!(
                "{k}: Input should be a valid list (got {})",
                type_name(other)
            )),
        }
    }
}

fn enum_value(v: &Value, allowed: &[&str]) -> VResult<String> {
    let s = strict_str(v)?;
    if allowed.contains(&s.as_str()) {
        Ok(s)
    } else {
        let quoted: Vec<String> = allowed.iter().map(|a| format!("'{a}'")).collect();
        let text = match quoted.split_last() {
            Some((last, rest)) if !rest.is_empty() => format!("{} or {last}", rest.join(", ")),
            Some((last, _)) => last.clone(),
            None => String::new(),
        };
        Err(format!("Input should be {text}"))
    }
}

/// Python `" ".join(v.split())`
pub fn collapse_whitespace(s: &str) -> String {
    s.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// 요청 `exclude_ingredients` 개수 상한.
pub const MAX_EXCLUDE_INGREDIENTS: usize = 20;

/// Phase 145: `reason_line` 최대 길이.
pub const REASON_LINE_MAX_CHARS: usize = 40;

/// Phase 150: `dish_type` 최대 길이.
pub const DISH_TYPE_MAX_CHARS: usize = 20;

pub fn truncate_chars(s: &str, n: usize) -> String {
    s.chars().take(n).collect()
}

// ---------------------------------------------------------------------------
// Agent output models
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct PriceOption {
    pub channel: String,
    pub store_name: String,
    pub product_name: String,
    pub price_krw: Option<i64>,
    pub price_display: String,
    pub distance_or_delivery: Option<String>,
    pub url: Option<String>,
    pub note: Option<String>,
}

impl PriceOption {
    pub fn from_value(v: &Value) -> VResult<Self> {
        let o = Obj::new(v, "PriceOption")?;
        Ok(PriceOption {
            channel: prefixed(
                "channel",
                o.get("channel")
                    .ok_or_else(|| "Field required".to_string())
                    .and_then(|v| enum_value(v, &PRICE_CHANNELS)),
            )?,
            store_name: o.req_str("store_name", 1, 120)?,
            product_name: o.req_str("product_name", 1, 200)?,
            price_krw: o.opt_int("price_krw", Some(0), None)?,
            price_display: o.req_str("price_display", 1, 100)?,
            distance_or_delivery: o.opt_str("distance_or_delivery", 120)?,
            url: o.opt_str("url", 500)?,
            note: o.opt_str("note", 200)?,
        })
    }
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct AvailableIngredient {
    pub name: String,
    pub required_amount: String,
    pub matched_item_id: Option<i64>,
    pub fridge_quantity: Option<f64>,
    pub fridge_unit: Option<String>,
    pub days_until_expiry: Option<i64>,
    /// Phase 150: 필요량과 냉장고 보유량이 같은 단위로 읽히고 보유가 모자라면 `Some(true)`.
    /// LLM 스키마에는 없고 검증 단계가 채운다. 아니면 직렬화하지 않는다(옛 결과·LLM 원본 호환).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub insufficient: Option<bool>,
}

impl AvailableIngredient {
    pub fn named(name: &str) -> Self {
        AvailableIngredient {
            name: name.to_string(),
            required_amount: "적당량".into(),
            matched_item_id: None,
            fridge_quantity: None,
            fridge_unit: None,
            days_until_expiry: None,
            insufficient: None,
        }
    }

    pub fn from_value(v: &Value) -> VResult<Self> {
        let o = Obj::new(v, "AvailableIngredient")?;
        Ok(AvailableIngredient {
            name: o.req_str("name", 1, 150)?,
            required_amount: o.str_default("required_amount", "적당량", 80)?,
            matched_item_id: o.opt_int("matched_item_id", None, None)?,
            fridge_quantity: o.opt_float("fridge_quantity")?,
            fridge_unit: o.opt_str("fridge_unit", usize::MAX)?,
            days_until_expiry: o.opt_int("days_until_expiry", None, None)?,
            insufficient: clean_insufficient(o.get("insufficient")),
        })
    }
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct MissingIngredient {
    pub name: String,
    pub required_amount: String,
    pub category: String,
    pub nearby_mart_options: Vec<PriceOption>,
    pub online_shopping_options: Vec<PriceOption>,
}

impl MissingIngredient {
    pub fn named(name: &str) -> Self {
        MissingIngredient {
            name: name.to_string(),
            required_amount: "1개".into(),
            category: "ETC".into(),
            nearby_mart_options: vec![],
            online_shopping_options: vec![],
        }
    }

    pub fn from_value(v: &Value) -> VResult<Self> {
        let o = Obj::new(v, "MissingIngredient")?;
        Ok(MissingIngredient {
            name: o.req_str("name", 1, 150)?,
            required_amount: o.str_default("required_amount", "1개", 80)?,
            category: match o.get("category") {
                None => "ETC".into(),
                Some(v) => prefixed("category", enum_value(v, &ITEM_CATEGORIES))?,
            },
            // Phase 223: 빈 가게 이름·가격 표시 후보는 목록에서만 뺀다(전체 실패 아님)
            nearby_mart_options: o.price_options("nearby_mart_options")?,
            online_shopping_options: o.price_options("online_shopping_options")?,
        })
    }
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct RecommendedMenu {
    pub title: String,
    pub summary: String,
    pub cook_minutes: Option<i64>,
    pub difficulty: String,
    pub recipe_url: Option<String>,
    pub recipe_source: String,
    pub youtube_url: Option<String>,
    pub youtube_video_id: Option<String>,
    pub youtube_title: Option<String>,
    pub used_expiring_items: Vec<String>,
    pub used_selected_items: Vec<String>,
    pub pantry_seasonings: Vec<String>,
    pub available_ingredients: Vec<AvailableIngredient>,
    pub missing_ingredients: Vec<MissingIngredient>,
    pub estimated_missing_cost_nearby_krw: Option<i64>,
    pub estimated_missing_cost_online_krw: Option<i64>,
    /// Phase 142: 서버가 계산한 임박(D≤3) 냉장고 재료 사용 수. LLM 스키마에는 없고(요구하지 않음),
    /// 검증을 거친 결과에만 채운다. 없으면 직렬화하지 않는다(이전 결과·LLM 원본).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub expiring_used_count: Option<i64>,
    /// Phase 145: 서버가 만든 추천 이유 한 줄(최대 40자, 예: `임박 재료 활용 · 두부 D-1, 우유 D-2`).
    /// LLM 스키마에는 없고 검증을 거친 결과에만 채운다. 없으면 직렬화하지 않는다.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reason_line: Option<String>,
    /// Phase 150: 서버가 공유 표(`dish_types`)로 붙인 메뉴 종류(`국물`·`볶음`·`구이`·`조림`·`무침/나물`·
    /// `면`·`밥`·`전`·`샐러드`·`기타`). LLM 스키마에는 없고 검증을 거친 결과에만 채운다.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub dish_type: Option<String>,
    /// Phase 257: 모델이 '실제 요리 후보' 가운데 고른 이름(요청마다 만드는 응답 형식의 enum 칸).
    /// [`crate::ai::dish_catalog::apply_catalog_choice`] 가 제목에 반영한 뒤 비운다. 저장·응답에는 싣지
    /// 않는다(직렬화하지 않음).
    #[serde(skip)]
    pub catalog_title: Option<String>,
}

/// Phase 257: `catalog_title` 읽기 — 글이 아니거나 비면 없음(전체 실패 아님), 150자로 자름.
pub fn clean_catalog_title(v: Option<&Value>) -> Option<String> {
    match v {
        Some(Value::String(s)) => {
            let c = s.trim();
            (!c.is_empty()).then(|| truncate_chars(c, 150))
        }
        _ => None,
    }
}

/// Phase 150: 저장된 `insufficient` 읽기 — `true` 만 남기고 나머지(거짓·다른 타입)는 없음.
pub fn clean_insufficient(v: Option<&Value>) -> Option<bool> {
    matches!(v, Some(Value::Bool(true))).then_some(true)
}

/// Phase 150: 저장된 `dish_type` 읽기 — 문자열이 아니거나 비면 없음, 20자로 자름.
pub fn clean_dish_type(v: Option<&Value>) -> Option<String> {
    match v {
        Some(Value::String(s)) => {
            let c = collapse_whitespace(s);
            (!c.is_empty()).then(|| truncate_chars(&c, DISH_TYPE_MAX_CHARS))
        }
        _ => None,
    }
}

/// `drop_invalid_video_id` validator
pub fn clean_video_id(v: Option<&Value>) -> Option<String> {
    match v {
        Some(Value::String(s)) => {
            let c = s.trim();
            YOUTUBE_VIDEO_ID_RE.is_match(c).then(|| c.to_string())
        }
        _ => None,
    }
}

/// `drop_oversized_youtube_url` validator
pub fn clean_youtube_url(v: Option<&Value>) -> Option<String> {
    match v {
        Some(Value::String(s)) => {
            let c = s.trim();
            (!c.is_empty() && c.chars().count() <= 500).then(|| c.to_string())
        }
        _ => None,
    }
}

/// `trim_youtube_title` validator
pub fn clean_youtube_title(v: Option<&Value>) -> Option<String> {
    match v {
        Some(Value::String(s)) => {
            let c = collapse_whitespace(s);
            (!c.is_empty()).then(|| truncate_chars(&c, 200))
        }
        _ => None,
    }
}

/// Phase 145: 저장된 `reason_line` 읽기 — 문자열이 아니거나 비면 없음, 40자로 자름.
pub fn clean_reason_line(v: Option<&Value>) -> Option<String> {
    match v {
        Some(Value::String(s)) => {
            let c = collapse_whitespace(s);
            (!c.is_empty()).then(|| truncate_chars(&c, REASON_LINE_MAX_CHARS))
        }
        _ => None,
    }
}

impl RecommendedMenu {
    /// 기본값으로 채운 메뉴 (Python `RecommendedMenu(title=..., summary=...)`).
    pub fn new(title: &str, summary: &str) -> Self {
        RecommendedMenu {
            title: title.into(),
            summary: summary.into(),
            cook_minutes: None,
            difficulty: "보통".into(),
            recipe_url: None,
            recipe_source: "웹 레시피".into(),
            youtube_url: None,
            youtube_video_id: None,
            youtube_title: None,
            used_expiring_items: vec![],
            used_selected_items: vec![],
            pantry_seasonings: vec![],
            available_ingredients: vec![],
            missing_ingredients: vec![],
            estimated_missing_cost_nearby_krw: None,
            estimated_missing_cost_online_krw: None,
            expiring_used_count: None,
            reason_line: None,
            dish_type: None,
            catalog_title: None,
        }
    }

    pub fn from_value(v: &Value) -> VResult<Self> {
        let o = Obj::new(v, "RecommendedMenu")?;
        let str_list = |k: &str| o.list(k, strict_str);
        Ok(RecommendedMenu {
            // Phase 223: 길이·범위 초과는 자르거나 비운다(유튜브 필드와 같은 방식). 제목·요약이 없거나 비면 실패.
            title: o.req_str_lenient("title", 150)?,
            summary: o.req_str_lenient("summary", 400)?,
            cook_minutes: o.opt_int_or_none("cook_minutes", 1, 300),
            difficulty: o.str_default_lenient("difficulty", "보통", 30)?,
            recipe_url: o.opt_str_or_none("recipe_url", 500)?,
            recipe_source: o.str_default_lenient("recipe_source", "웹 레시피", 80)?,
            youtube_url: clean_youtube_url(o.get("youtube_url")),
            youtube_video_id: clean_video_id(o.get("youtube_video_id")),
            youtube_title: clean_youtube_title(o.get("youtube_title")),
            used_expiring_items: str_list("used_expiring_items")?,
            used_selected_items: str_list("used_selected_items")?,
            pantry_seasonings: str_list("pantry_seasonings")?,
            available_ingredients: o
                .list("available_ingredients", AvailableIngredient::from_value)?,
            missing_ingredients: o.list("missing_ingredients", MissingIngredient::from_value)?,
            estimated_missing_cost_nearby_krw: o.opt_int(
                "estimated_missing_cost_nearby_krw",
                Some(0),
                None,
            )?,
            estimated_missing_cost_online_krw: o.opt_int(
                "estimated_missing_cost_online_krw",
                Some(0),
                None,
            )?,
            expiring_used_count: o.opt_int("expiring_used_count", Some(0), None)?,
            reason_line: clean_reason_line(o.get("reason_line")),
            dish_type: clean_dish_type(o.get("dish_type")),
            // Phase 257: 형식을 지키지 않은 값도 받는다(뒤에서 후보 목록과 맞춰 본다)
            catalog_title: clean_catalog_title(o.get("catalog_title")),
        })
    }
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct AgentOutput {
    pub resolved_region: String,
    pub fridge_only: bool,
    pub selected_item_ids: Vec<i64>,
    pub selected_item_names: Vec<String>,
    pub fallback_notice: Option<String>,
    pub menus: Vec<RecommendedMenu>,
}

impl Default for AgentOutput {
    fn default() -> Self {
        AgentOutput {
            resolved_region: NEUTRAL_REGION.into(),
            fridge_only: false,
            selected_item_ids: vec![],
            selected_item_names: vec![],
            fallback_notice: None,
            menus: vec![],
        }
    }
}

/// `trim_fallback_notice` validator
pub fn clean_fallback_notice(v: Option<&Value>) -> Option<String> {
    match v {
        Some(Value::String(s)) => {
            let c = collapse_whitespace(s);
            (!c.is_empty()).then(|| truncate_chars(&c, 300))
        }
        _ => None,
    }
}

impl AgentOutput {
    pub fn with_menus(resolved_region: &str, menus: Vec<RecommendedMenu>) -> Self {
        AgentOutput {
            resolved_region: resolved_region.into(),
            menus,
            ..Default::default()
        }
    }

    /// `MenuRecommendationAgentOutput.model_validate(value)`
    pub fn from_value(v: &Value) -> VResult<Self> {
        let o = Obj::new(v, "MenuRecommendationAgentOutput")?;
        Ok(AgentOutput {
            resolved_region: o.str_default("resolved_region", NEUTRAL_REGION, 120)?,
            fridge_only: o.bool_default("fridge_only", false)?,
            selected_item_ids: o.list("selected_item_ids", lax_int)?,
            selected_item_names: o.list("selected_item_names", strict_str)?,
            fallback_notice: clean_fallback_notice(o.get("fallback_notice")),
            menus: o.list("menus", RecommendedMenu::from_value)?,
        })
    }

    /// `model_validate_json`
    pub fn from_json_str(s: &str) -> VResult<Self> {
        let v: Value = serde_json::from_str(s).map_err(|e| format!("Invalid JSON: {e}"))?;
        Self::from_value(&v)
    }

    /// `model_dump_json()` (compact, UTF-8)
    pub fn to_json_string(&self) -> String {
        serde_json::to_string(self).expect("serialize agent output")
    }
}

// ---------------------------------------------------------------------------
// Request
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq)]
pub struct MenuRecommendationRequest {
    pub servings: i64,
    pub max_cook_minutes: Option<i64>,
    pub style_preference: Option<String>,
    pub exclude_ingredients: Vec<String>,
    pub prioritize_expiring: bool,
    pub selected_item_ids: Vec<i64>,
    pub fridge_only: bool,
    pub provider_preference: Option<String>,
    // Phase 259: 좌표(`latitude`·`longitude`) 칸을 없앴다. 예전 앱은 계속 보내지만 서버는 읽지 않고 버린다
    // ([`MenuRecommendationRequest::from_value`]). 저장·워커 요청의 JSON 에는 키만 `null` 로 남는다.
    // Phase 261: 동네 기능을 없앴다 — 직접 적은 지역(`region_override`) 칸도 같은 방식으로 없앴다.
}

impl Default for MenuRecommendationRequest {
    fn default() -> Self {
        MenuRecommendationRequest {
            servings: 2,
            max_cook_minutes: None,
            style_preference: None,
            exclude_ingredients: vec![],
            prioritize_expiring: true,
            selected_item_ids: vec![],
            fridge_only: false,
            provider_preference: None,
        }
    }
}

/// 줄바꿈 허용 여부 (Phase 109 제어 문자 규칙).
#[derive(Clone, Copy)]
enum Lines {
    Single,
    Multi,
}

fn text_rule(s: &str, lines: Lines) -> VResult<()> {
    let r = match lines {
        Lines::Single => crate::text::line_rule(s),
        Lines::Multi => crate::text::multiline_rule(s),
    };
    r.map_err(|(_, m)| m)
}

/// 정규화(Phase 109: 형식 문자 제거·NFC·앞뒤 공백 제거) 후 빈 값은 None, 아니면 제어 문자·길이 검사.
fn blank_to_none(
    v: Option<&Value>,
    field: &str,
    max: usize,
    lines: Lines,
) -> VResult<Option<String>> {
    match v {
        None | Some(Value::Null) => Ok(None),
        Some(Value::String(s)) => {
            let t = crate::text::normalize_text(s);
            if t.is_empty() {
                Ok(None)
            } else {
                prefixed(field, text_rule(&t, lines))?;
                prefixed(field, check_len(&t, 0, max))?;
                Ok(Some(t))
            }
        }
        Some(other) => Err(format!(
            "{field}: Input should be a valid string (got {})",
            type_name(other)
        )),
    }
}

impl MenuRecommendationRequest {
    /// Pydantic 검증 → 실패 시 (loc 필드, 메시지)
    pub fn from_value(v: &Value) -> VResult<Self> {
        let o = Obj::new(v, "body")?;
        let servings = match o.get("servings") {
            None => 2,
            Some(v) => {
                let i = prefixed("servings", lax_int(v))?;
                if !(1..=10).contains(&i) {
                    return Err("servings: Input should be between 1 and 10".into());
                }
                i
            }
        };
        let max_cook_minutes = o.opt_int("max_cook_minutes", Some(5), Some(240))?;
        let style_preference = blank_to_none(
            o.get("style_preference"),
            "style_preference",
            120,
            Lines::Multi,
        )?;
        // normalize_exclude_list (mode="before")
        let exclude_raw: Vec<Value> = match o.get("exclude_ingredients") {
            None | Some(Value::Null) => vec![],
            Some(Value::Array(a)) => a.clone(),
            Some(Value::String(s)) => s.chars().map(|c| Value::String(c.to_string())).collect(),
            Some(Value::Bool(false)) => vec![],
            Some(Value::Number(n)) if n.as_f64() == Some(0.0) => vec![],
            Some(Value::Object(m)) => m.keys().map(|k| Value::String(k.clone())).collect(),
            Some(other) => {
                return Err(format!(
                    "exclude_ingredients: Input should be a valid list (got {})",
                    type_name(other)
                ));
            }
        };
        let exclude_ingredients: Vec<String> = exclude_raw
            .iter()
            .filter_map(|v| v.as_str())
            .map(crate::text::normalize_text)
            .filter(|s| !s.is_empty())
            .collect();
        if exclude_ingredients.len() > MAX_EXCLUDE_INGREDIENTS {
            return Err(format!(
                "exclude_ingredients: List should have at most {MAX_EXCLUDE_INGREDIENTS} items"
            ));
        }
        for (i, s) in exclude_ingredients.iter().enumerate() {
            let field = format!("exclude_ingredients.{i}");
            prefixed(&field, text_rule(s, Lines::Single))?;
            prefixed(&field, check_len(s, 1, 50))?;
        }
        let prioritize_expiring = o.bool_default("prioritize_expiring", true)?;
        let selected_item_ids = match o.get("selected_item_ids") {
            None | Some(Value::Null) => vec![],
            Some(Value::Array(a)) => {
                if a.len() > 200 {
                    return Err("selected_item_ids: List should have at most 200 items".into());
                }
                let mut ids = Vec::with_capacity(a.len());
                for (i, v) in a.iter().enumerate() {
                    let id = match v {
                        Value::Number(n) if n.is_i64() => n.as_i64().unwrap(),
                        _ => {
                            return Err(format!(
                                "selected_item_ids.{i}: Input should be a valid integer"
                            ));
                        }
                    };
                    if id <= 0 {
                        return Err(format!(
                            "selected_item_ids.{i}: Input should be greater than 0"
                        ));
                    }
                    ids.push(id);
                }
                let mut deduped: Vec<i64> = Vec::new();
                for id in ids {
                    if !deduped.contains(&id) {
                        deduped.push(id);
                    }
                }
                if deduped.len() > MAX_SELECTED_ITEM_IDS {
                    return Err(format!(
                        "selected_item_ids: Value error, selected_item_ids는 최대 {MAX_SELECTED_ITEM_IDS}개까지 선택할 수 있습니다."
                    ));
                }
                deduped
            }
            Some(other) => {
                return Err(format!(
                    "selected_item_ids: Input should be a valid list (got {})",
                    type_name(other)
                ));
            }
        };
        let fridge_only = o.bool_default("fridge_only", false)?;
        let provider_preference = match o.get("provider_preference") {
            None | Some(Value::Null) => None,
            Some(v) => Some(prefixed(
                "provider_preference",
                enum_value(v, &PROVIDER_PREFERENCES),
            )?),
        };
        // Phase 259: `latitude`·`longitude` 는 읽지 않는다. 예전 앱이 보내도 값을 꺼내지 않으므로(형식·범위
        // 검사도 하지 않는다 — 어떤 값이든 422 가 아니다) 좌표는 요청 본문 밖으로 나오지 않는다.
        // Phase 261: `region_override` 도 읽지 않는다. 예전 앱이 보내도 값을 꺼내지 않는다(형식·길이 검사도
        // 하지 않는다 — 어떤 값이든 422 가 아니다).
        Ok(MenuRecommendationRequest {
            servings,
            max_cook_minutes,
            style_preference,
            exclude_ingredients,
            prioritize_expiring,
            selected_item_ids,
            fridge_only,
            provider_preference,
        })
    }

    /// 요청 본문 파싱 (실패 시 422).
    pub fn parse_body(v: &Value) -> Result<Self, AppError> {
        Self::from_value(v).map_err(|msg| body_validation_error(&msg))
    }

    /// `model_dump(mode="json")`
    ///
    /// Phase 259: `latitude`·`longitude` 키는 저장된 행·워커 계약과 모양을 맞추려고 남기되 값은 항상 `null`.
    /// Phase 261: `region_override` 키도 같다(값은 항상 `null`).
    pub fn to_json(&self) -> Value {
        json!({
            "servings": self.servings,
            "max_cook_minutes": self.max_cook_minutes,
            "style_preference": self.style_preference,
            "exclude_ingredients": self.exclude_ingredients,
            "prioritize_expiring": self.prioritize_expiring,
            "selected_item_ids": self.selected_item_ids,
            "fridge_only": self.fridge_only,
            "provider_preference": self.provider_preference,
            "latitude": Value::Null,
            "longitude": Value::Null,
            "region_override": Value::Null,
        })
    }

    /// Phase 258: DB(`request_context_json`)·워커 요청에 남기는 요청 조건 — 좌표 키는 그대로, 값은 `null`.
    /// Phase 259: 요청에 좌표 칸이 없어져 [`Self::to_json`] 과 같다(부르는 곳의 뜻을 남기려고 이름을 둔다).
    pub fn to_json_without_coordinates(&self) -> Value {
        self.to_json()
    }
}

// ---------------------------------------------------------------------------
// Usage / quota / responses
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct AiQuotaBucketStatus {
    pub bucket: String,
    pub label: String,
    pub model_name: String,
    pub configured: bool,
    pub token_limit: i64,
    pub tokens_used: i64,
    pub tokens_remaining: i64,
    pub token_usage_percent: f64,
    pub request_limit: Option<i64>,
    pub requests_used: i64,
    pub requests_remaining: Option<i64>,
    pub search_limit: i64,
    pub searches_used: i64,
    pub searches_remaining: i64,
    pub status: String,
    #[serde(with = "crate::time::serde_dt")]
    pub resets_at: DateTime<Utc>,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct UsageBreakdownEntry {
    pub provider: String,
    pub model_name: String,
    pub task_role: String,
    pub request_count: i64,
    pub input_tokens: i64,
    pub output_tokens: i64,
    pub total_tokens: i64,
    pub search_calls: i64,
}

#[derive(Debug, Clone, PartialEq, Default, Serialize)]
pub struct UsageSummary {
    pub total_tokens: i64,
    pub input_tokens: i64,
    pub output_tokens: i64,
    pub search_calls: i64,
    pub models_used: Vec<String>,
    pub breakdown: Vec<UsageBreakdownEntry>,
    /// Phase 148: Python 워커 결정 노드가 고른 실행 등급 `{tier, reason, decided_by, escalated_from?,
    /// price_lookup}` (워커 결과일 때만, 저장 결과 메타데이터에서 읽음)
    #[serde(skip_serializing_if = "Option::is_none")]
    pub route: Option<Value>,
}

#[derive(Debug, Clone, Serialize)]
pub struct AiMenuStatusResponse {
    pub ai_menu_mode: String,
    pub pipeline_mode: String,
    pub openai_model: String,
    pub fallback_models: Vec<String>,
    pub api_key_configured: bool,
    pub daiso_mcp_enabled: bool,
    pub daily_limit: i64,
    pub used_today: i64,
    pub remaining_today: i64,
    #[serde(with = "crate::time::serde_dt_opt")]
    pub resets_at: Option<DateTime<Utc>>,
    pub today_recommendation_id: Option<i64>,
    pub routing_strategy: String,
    pub strict_free_tier_guard: bool,
    pub active_providers: Vec<String>,
    pub quotas: Vec<AiQuotaBucketStatus>,
}

#[derive(Debug, Clone, Serialize)]
pub struct AiUsageRun {
    pub recommendation_id: i64,
    pub status: String,
    pub provider_preference: String,
    pub requested_by_nickname: Option<String>,
    #[serde(with = "crate::time::serde_dt")]
    pub created_at: DateTime<Utc>,
    pub usage_summary: UsageSummary,
}

#[derive(Debug, Clone, Serialize)]
pub struct AiUsageResponse {
    pub routing_strategy: String,
    pub strict_free_tier_guard: bool,
    pub quota_reset_timezone: String,
    #[serde(with = "crate::time::serde_dt")]
    pub resets_at: DateTime<Utc>,
    pub quotas: Vec<AiQuotaBucketStatus>,
    pub recent_runs: Vec<AiUsageRun>,
}

/// Phase 164: 응답 메뉴 = 저장한 메뉴 + 이 가구의 평가(`LIKE`/`DISLIKE`, 응답 때 계산, 없으면 생략).
#[derive(Debug, Clone, Serialize)]
pub struct ResponseMenu {
    #[serde(flatten)]
    pub menu: RecommendedMenu,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub feedback: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
pub struct MenuRecommendationResponse {
    pub id: i64,
    pub household_id: i64,
    pub requested_by_nickname: Option<String>,
    /// Phase 186: 새 요청 대신 다른 가족이 진행 중인 추천을 돌려줬다(이번 요청의 조건은 쓰이지 않음). 그때만 `true`.
    #[serde(skip_serializing_if = "std::ops::Not::not")]
    pub shared_from_other_member: bool,
    pub model_name: String,
    pub status: String,
    pub progress_stage: Option<String>,
    pub error_code: Option<String>,
    pub error_message: Option<String>,
    pub resolved_region: String,
    pub fridge_only: bool,
    pub selected_item_ids: Vec<i64>,
    pub selected_item_names: Vec<String>,
    pub fallback_notice: Option<String>,
    pub menus: Vec<ResponseMenu>,
    pub usage_summary: UsageSummary,
    #[serde(with = "crate::time::serde_dt")]
    pub created_at: DateTime<Utc>,
    /// Phase 152: 이 추천을 요청한 조건(저장된 `request_context_json`에서 읽음, 읽지 못하면 생략).
    /// 기존 키 순서를 바꾸지 않도록 맨 뒤에 둔다.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub request_conditions: Option<RequestConditions>,
}

/// Phase 152: 추천 응답의 요청 조건 — 앱이 `조건보다 김` 등을 그 추천의 조건으로 표시.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct RequestConditions {
    pub servings: i64,
    pub max_cook_minutes: Option<i64>,
    pub fridge_only: bool,
    pub prioritize_expiring: bool,
}

impl RequestConditions {
    /// 저장된 요청 JSON(`MenuRecommendationRequest::to_json`)에서 읽는다. JSON 객체가 아니거나
    /// `servings`가 정수가 아니면 `None`. 예전 기록에 없는 키는 요청 기본값(`max_cook_minutes` 없음,
    /// `fridge_only` false, `prioritize_expiring` true)으로 본다.
    pub fn from_context_json(raw: &str) -> Option<Self> {
        let v: Value = serde_json::from_str(raw).ok()?;
        let o = v.as_object()?;
        let servings = o.get("servings")?.as_i64()?;
        let max_cook_minutes = match o.get("max_cook_minutes") {
            None | Some(Value::Null) => None,
            Some(m) => Some(m.as_i64()?),
        };
        let flag = |key: &str, default: bool| match o.get(key) {
            None | Some(Value::Null) => Some(default),
            Some(b) => b.as_bool(),
        };
        Some(RequestConditions {
            servings,
            max_cook_minutes,
            fridge_only: flag("fridge_only", false)?,
            prioritize_expiring: flag("prioritize_expiring", true)?,
        })
    }
}

// ---------------------------------------------------------------------------
// add-to-shopping
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq)]
pub struct MissingIngredientShoppingEntry {
    pub name: String,
    pub category: String,
    pub quantity: Decimal,
    pub unit: String,
    pub memo: Option<String>,
}

fn lax_decimal(v: &Value) -> VResult<Decimal> {
    use std::str::FromStr;
    match v {
        Value::Number(n) => {
            if let Some(i) = n.as_i64() {
                Ok(Decimal::from(i))
            } else {
                Decimal::from_str(&n.to_string())
                    .or_else(|_| Decimal::from_scientific(&n.to_string()))
                    .map_err(|_| "Input should be a valid decimal".to_string())
            }
        }
        Value::String(s) => Decimal::from_str(s.trim())
            .or_else(|_| Decimal::from_scientific(s.trim()))
            .map_err(|_| "Input should be a valid decimal".to_string()),
        _ => Err("Decimal input should be an integer, float, string or Decimal object".into()),
    }
}

/// `generated`: AI 가 만든 값(부족 재료 이름)이면 제어 문자를 거절하지 않고 공백으로 바꾼다 (Phase 116).
fn strip_required(
    o: &Obj,
    k: &str,
    default: Option<&str>,
    max: usize,
    generated: bool,
) -> VResult<String> {
    let s = match o.get(k) {
        None => match default {
            Some(d) => return Ok(d.to_string()),
            None => return Err(format!("{k}: Field required")),
        },
        Some(v) => {
            let raw = prefixed(k, strict_str(v))?;
            if generated {
                crate::text::normalize_text(&crate::text::sanitize_generated_line(&raw))
            } else {
                crate::text::normalize_text(&raw)
            }
        }
    };
    // Phase 109: 한 줄 필드 — 정규화 후 제어 문자(줄바꿈 포함) 거절
    prefixed(k, text_rule(&s, Lines::Single))?;
    prefixed(k, check_len(&s, 1, max))?;
    Ok(s)
}

impl MissingIngredientShoppingEntry {
    pub fn from_value(v: &Value) -> VResult<Self> {
        let o = Obj::new(v, "MissingIngredientShoppingEntry")?;
        // Phase 109: `POST /shopping-items` 와 같은 공통 수량 규칙(소수 2자리 반올림, `> 0`, 상한).
        // 예전에는 `> 0` 만 봐서 `0.001` 이 0 으로 저장되고 PG 에서 큰 값이 `500` 이었다.
        let raw_quantity = match o.get("quantity") {
            None => Decimal::ONE,
            Some(v) => prefixed("quantity", lax_decimal(v))?,
        };
        let quantity = prefixed(
            "quantity",
            crate::routes::items::common::quantity_rule(raw_quantity).map_err(|(_, m)| m),
        )?;
        Ok(MissingIngredientShoppingEntry {
            // Phase 116: 이름은 앱이 AI 추천 결과(부족 재료)를 그대로 돌려보내는 값 — 줄바꿈·탭이 섞여도
            // 요청 전체를 `422` 로 거절하지 않고 공백으로 바꿔 저장한다(직접 입력 `POST /shopping-items` 는 그대로 거절).
            name: strip_required(&o, "name", None, 150, true)?,
            category: match o.get("category") {
                None => "ETC".into(),
                Some(v) => prefixed("category", enum_value(v, &ITEM_CATEGORIES))?,
            },
            quantity,
            unit: strip_required(&o, "unit", Some("개"), 30, false)?,
            memo: blank_to_none(o.get("memo"), "memo", 500, Lines::Multi)?,
        })
    }
}

/// `"items.0.category: msg"` 형태의 검증 메시지 → 422 (`loc = ["body", "items", 0, "category"]`).
pub fn body_validation_error(msg: &str) -> AppError {
    if let Some((path, m)) = msg.split_once(": ")
        && !path.is_empty()
        && !path.contains(' ')
    {
        let mut loc: Vec<&str> = vec!["body"];
        loc.extend(path.split('.').filter(|s| !s.is_empty() && *s != "body"));
        return AppError::validation_typed(&loc, error_type_for(m), m);
    }
    AppError::validation(&["body"], msg)
}

/// Phase 109: 다른 라우터(`POST /shopping-items` 등)와 같은 Pydantic `type` 을 메시지로 고른다.
fn error_type_for(msg: &str) -> &'static str {
    if msg == "Input should be greater than 0" {
        "greater_than"
    } else if msg.starts_with("Input should be less than or equal to") {
        "less_than_equal"
    } else if msg.starts_with("Input should be greater than or equal to") {
        "greater_than_equal"
    } else if msg.starts_with("String should match pattern") {
        crate::extract::NUL_ERROR_TYPE
    } else if msg.starts_with("String should have at least") {
        "string_too_short"
    } else if msg.starts_with("String should have at most") {
        "string_too_long"
    } else {
        "value_error"
    }
}

pub fn parse_add_to_shopping(v: &Value) -> Result<Vec<MissingIngredientShoppingEntry>, AppError> {
    let inner = || -> VResult<Vec<MissingIngredientShoppingEntry>> {
        let o = Obj::new(v, "body")?;
        let items = match o.get("items") {
            None => return Err("items: Field required".into()),
            Some(Value::Array(a)) => a,
            Some(_) => return Err("items: Input should be a valid list".into()),
        };
        if items.is_empty() {
            return Err("items: List should have at least 1 item after validation, not 0".into());
        }
        if items.len() > 30 {
            return Err("items: List should have at most 30 items after validation".into());
        }
        items
            .iter()
            .enumerate()
            .map(|(i, v)| {
                MissingIngredientShoppingEntry::from_value(v).map_err(|e| format!("items.{i}.{e}"))
            })
            .collect()
    };
    inner().map_err(|msg| body_validation_error(&msg))
}

#[derive(Debug, Clone, Serialize)]
pub struct AddMissingToShoppingResponse {
    pub added_count: i64,
    pub shopping_item_ids: Vec<i64>,
    /// 이미 장보기에 (아직 사지 않은 상태로) 있거나 같은 요청에 두 번 들어 있어 건너뛴 이름 (Phase 73)
    pub skipped_names: Vec<String>,
}

#[cfg(test)]
mod tests {
    use super::*;

    fn req(v: Value) -> VResult<MenuRecommendationRequest> {
        MenuRecommendationRequest::from_value(&v)
    }

    #[test]
    fn request_selected_item_ids_dedupe_and_defaults() {
        assert_eq!(
            req(json!({"selected_item_ids": [5, 3, 5, 3, 9]}))
                .unwrap()
                .selected_item_ids,
            vec![5, 3, 9]
        );
        let d = req(json!({})).unwrap();
        assert!(!d.fridge_only);
        assert!(d.selected_item_ids.is_empty());
        assert!(
            req(json!({"selected_item_ids": null}))
                .unwrap()
                .selected_item_ids
                .is_empty()
        );
        assert_eq!(
            req(json!({"selected_item_ids": vec![1; 31]}))
                .unwrap()
                .selected_item_ids
                .len(),
            1
        );
    }

    #[test]
    fn request_selected_item_ids_rejects_invalid() {
        let too_many: Vec<i64> = (1..32).collect();
        for bad in [
            json!([0]),
            json!([-1]),
            json!(["7"]),
            json!([true]),
            json!([1.0]),
            json!(too_many),
            json!([9_223_372_036_854_775_808u64]),
        ] {
            assert!(req(json!({"selected_item_ids": bad})).is_err(), "{bad}");
        }
        assert!(req(json!({"fridge_only": "maybe"})).is_err());
        assert!(req(json!({"provider_preference": "gpt-6-luna"})).is_err());
        assert_eq!(
            req(json!({"provider_preference": "openai_bulk"}))
                .unwrap()
                .provider_preference
                .as_deref(),
            Some("openai_bulk")
        );
        assert_eq!(req(json!({})).unwrap().provider_preference, None);
    }

    #[test]
    fn request_lax_coercion_matches_pydantic() {
        assert_eq!(req(json!({"servings": true})).unwrap().servings, 1);
        assert_eq!(req(json!({"servings": " 3 "})).unwrap().servings, 3);
        assert_eq!(req(json!({"servings": 3.0})).unwrap().servings, 3);
        assert!(req(json!({"servings": 3.5})).is_err());
        assert!(req(json!({"servings": 11})).is_err());
        assert!(req(json!({"fridge_only": "yes"})).unwrap().fridge_only);
        assert!(req(json!({"fridge_only": 2})).is_err());
        // Phase 259: 좌표는 읽지 않고 버린다 — 어떤 값이 와도 422 가 아니고, 보내지 않은 요청과 같다
        for coords in [
            json!({"latitude": "37.5", "longitude": 127.0}),
            json!({"latitude": 999, "longitude": -999.5}),
            json!({"latitude": "서울", "longitude": [1, 2]}),
            json!({"latitude": {"a": 1}, "longitude": true}),
            json!({"latitude": null, "longitude": null}),
        ] {
            let parsed = req(coords).unwrap();
            assert_eq!(parsed, req(json!({})).unwrap());
            assert!(parsed.to_json()["latitude"].is_null());
            assert!(parsed.to_json()["longitude"].is_null());
        }
        assert_eq!(
            req(json!({"exclude_ingredients": [" a ", "", 3, "b"]}))
                .unwrap()
                .exclude_ingredients,
            vec!["a", "b"]
        );
        assert_eq!(
            req(json!({"exclude_ingredients": "abc"}))
                .unwrap()
                .exclude_ingredients,
            vec!["a", "b", "c"]
        );
        assert!(req(json!({"exclude_ingredients": ["x".repeat(51)]})).is_err());
        assert_eq!(
            req(json!({"style_preference": "   "}))
                .unwrap()
                .style_preference,
            None
        );
        assert_eq!(
            crate::services::activity::python_json_dumps(&req(json!({})).unwrap().to_json()),
            r#"{"servings": 2, "max_cook_minutes": null, "style_preference": null, "exclude_ingredients": [], "prioritize_expiring": true, "selected_item_ids": [], "fridge_only": false, "provider_preference": null, "latitude": null, "longitude": null, "region_override": null}"#
        );
    }

    #[test]
    fn recommended_menu_drops_malformed_youtube_fields() {
        let m = RecommendedMenu::from_value(&json!({
            "title": "메뉴", "summary": "요약",
            "youtube_video_id": "not-a-valid-id", "youtube_title": "  제목   공백 "
        }))
        .unwrap();
        assert_eq!(m.youtube_video_id, None);
        assert_eq!(m.youtube_title.as_deref(), Some("제목 공백"));
        let m = RecommendedMenu::from_value(
            &json!({"title": "a", "summary": "b", "youtube_url": "x".repeat(600)}),
        )
        .unwrap();
        assert_eq!(m.youtube_url, None);
        let m = RecommendedMenu::from_value(
            &json!({"title": "a", "summary": "b", "youtube_video_id": "AbCdEfGhI_-"}),
        )
        .unwrap();
        assert_eq!(m.youtube_video_id.as_deref(), Some("AbCdEfGhI_-"));
    }

    #[test]
    fn agent_output_dump_matches_pydantic() {
        let mut menu = RecommendedMenu::new("a", "b");
        let mut ing = AvailableIngredient::named("x");
        ing.fridge_quantity = Some(400.0);
        menu.available_ingredients.push(ing);
        let out = AgentOutput::with_menus("서울", vec![menu]);
        assert_eq!(
            out.to_json_string(),
            r#"{"resolved_region":"서울","fridge_only":false,"selected_item_ids":[],"selected_item_names":[],"fallback_notice":null,"menus":[{"title":"a","summary":"b","cook_minutes":null,"difficulty":"보통","recipe_url":null,"recipe_source":"웹 레시피","youtube_url":null,"youtube_video_id":null,"youtube_title":null,"used_expiring_items":[],"used_selected_items":[],"pantry_seasonings":[],"available_ingredients":[{"name":"x","required_amount":"적당량","matched_item_id":null,"fridge_quantity":400.0,"fridge_unit":null,"days_until_expiry":null}],"missing_ingredients":[],"estimated_missing_cost_nearby_krw":null,"estimated_missing_cost_online_krw":null}]}"#
        );
        assert_eq!(
            AgentOutput::from_json_str(&out.to_json_string()).unwrap(),
            out
        );
        // lax: numeric strings for ints/floats, enum strictness
        let ing = AvailableIngredient::from_value(
            &json!({"name": "a", "matched_item_id": "5", "fridge_quantity": "1.5"}),
        )
        .unwrap();
        assert_eq!(
            (ing.matched_item_id, ing.fridge_quantity),
            (Some(5), Some(1.5))
        );
        assert!(AvailableIngredient::from_value(&json!({"name": 5})).is_err());
        assert!(
            AgentOutput::from_value(&json!({"menus": [{"title": "a", "summary": "b", "missing_ingredients": [{"name": "x", "category": "fresh"}]}]}))
                .is_err()
        );
    }
}
