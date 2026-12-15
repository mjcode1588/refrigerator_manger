//! 네이버 쇼핑 검색 API(`GET /v1/search/shop.json`)로 부족 재료의 실제 쇼핑몰별 가격을 조회한다.
//!
//! - 인증: `X-Naver-Client-Id` / `X-Naver-Client-Secret` 헤더 (`NAVER_CLIENT_ID`, `NAVER_CLIENT_SECRET`).
//!   키가 비어 있으면 조회하지 않고 LLM 이 조사한 가격을 그대로 쓴다.
//! - 결과는 쇼핑몰마다 "검색 관련도가 가장 높은 상품 1개"를 골라 같은 품목끼리 비교한다.
//!   (쇼핑몰별 최저가를 고르면 소용량·부속품 같은 다른 상품이 섞이기 쉽다.)
//! - 중앙값 대비 지나치게 싸거나 비싼 결과(대용량·소포장·부속품)는 제외한다.
//! - 키·시크릿은 로그·오류 메시지에 남기지 않는다.

use std::time::Duration;

use async_trait::async_trait;
use serde_json::Value;

use crate::ai::schema::{PRICE_CHANNELS, PriceOption, truncate_chars};
use crate::ai::tools::html_unescape;
use crate::config::Settings;

pub const NAVER_SHOPPING_ENDPOINT: &str = "https://openapi.naver.com/v1/search/shop.json";
/// 결과 비고 문구 (앱에 그대로 표시된다).
pub const NAVER_SHOPPING_NOTE: &str = "네이버 쇼핑 검색 기준";
/// 네이버 가격비교(카탈로그) 상품의 `mallName` 값과 그 표시 이름.
const NAVER_CATALOG_MALL: &str = "네이버";
const NAVER_CATALOG_LABEL: &str = "네이버 가격비교";
/// 중앙값 대비 허용 범위 (이 범위를 벗어나면 다른 규격·부속품으로 보고 제외).
const OUTLIER_LOW_RATIO: f64 = 0.4;
const OUTLIER_HIGH_RATIO: f64 = 2.5;

/// 네이버 쇼핑 검색 결과 1건 (필요한 필드만).
#[derive(Debug, Clone, PartialEq)]
pub struct ShopItem {
    pub title: String,
    pub link: String,
    pub lprice: Option<i64>,
    pub mall_name: String,
    /// 1~3: 일반 상품(가격비교/비매칭/매칭), 4~6 중고, 7~9 단종, 10~12 판매예정.
    pub product_type: Option<i64>,
}

#[async_trait]
pub trait ShoppingSearchApi: Send + Sync {
    /// 관련도순 검색 결과. 오류 메시지에는 인증 정보가 들어가지 않는다.
    async fn search(&self, settings: &Settings, query: &str) -> Result<Vec<ShopItem>, String>;
}

pub struct HttpNaverShopping {
    pub http: reqwest::Client,
}

fn str_field(v: &Value, key: &str) -> String {
    match v.get(key) {
        Some(Value::String(s)) => s.trim().to_string(),
        Some(Value::Number(n)) => n.to_string(),
        _ => String::new(),
    }
}

fn int_field(v: &Value, key: &str) -> Option<i64> {
    match v.get(key) {
        Some(Value::Number(n)) => n.as_i64(),
        Some(Value::String(s)) => s.trim().parse::<i64>().ok(),
        _ => None,
    }
}

/// 네이버 응답 JSON → `ShopItem` 목록.
pub fn parse_shop_response(body: &Value) -> Vec<ShopItem> {
    body.get("items")
        .and_then(|i| i.as_array())
        .into_iter()
        .flatten()
        .map(|it| ShopItem {
            title: str_field(it, "title"),
            link: str_field(it, "link"),
            lprice: int_field(it, "lprice").filter(|p| *p > 0),
            mall_name: str_field(it, "mallName"),
            product_type: int_field(it, "productType"),
        })
        .collect()
}

#[async_trait]
impl ShoppingSearchApi for HttpNaverShopping {
    async fn search(&self, settings: &Settings, query: &str) -> Result<Vec<ShopItem>, String> {
        let display = settings.naver_shopping_display.clamp(1, 100).to_string();
        let resp = self
            .http
            .get(&settings.naver_shopping_url)
            .query(&[
                ("query", query),
                ("display", display.as_str()),
                ("start", "1"),
                ("sort", "sim"),
                // 중고·렌탈·해외직구/구매대행 제외
                ("exclude", "used:rental:cbshop"),
            ])
            .header("X-Naver-Client-Id", settings.naver_client_id.trim())
            .header("X-Naver-Client-Secret", settings.naver_client_secret.trim())
            .timeout(Duration::from_secs_f64(
                settings.naver_shopping_timeout_seconds.max(0.001),
            ))
            .send()
            .await
            .map_err(|e| {
                if e.is_timeout() {
                    "naver shopping search timed out".to_string()
                } else {
                    "naver shopping search request failed".to_string()
                }
            })?;
        let status = resp.status().as_u16();
        if status != 200 {
            return Err(format!("naver shopping search HTTP {status}"));
        }
        let body: Value = resp
            .json()
            .await
            .map_err(|_| "naver shopping search returned invalid JSON".to_string())?;
        Ok(parse_shop_response(&body))
    }
}

/// `<b>두부</b>` 같은 강조 태그 제거 + HTML 엔티티 해제 + 공백 정리.
pub fn clean_title(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    let mut in_tag = false;
    for c in raw.chars() {
        match c {
            '<' => in_tag = true,
            '>' if in_tag => in_tag = false,
            _ if !in_tag => out.push(c),
            _ => {}
        }
    }
    html_unescape(&out)
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
}

pub fn format_krw(price: i64) -> String {
    let digits = price.abs().to_string();
    let mut grouped = String::new();
    for (i, c) in digits.chars().enumerate() {
        if i > 0 && (digits.len() - i).is_multiple_of(3) {
            grouped.push(',');
        }
        grouped.push(c);
    }
    format!("{}{grouped}원", if price < 0 { "-" } else { "" })
}

fn mall_label(mall: &str) -> String {
    if mall == NAVER_CATALOG_MALL {
        NAVER_CATALOG_LABEL.to_string()
    } else {
        mall.to_string()
    }
}

fn mall_key(label: &str) -> String {
    label.to_lowercase().split_whitespace().collect()
}

fn median(sorted: &[i64]) -> f64 {
    let n = sorted.len();
    if n % 2 == 1 {
        sorted[n / 2] as f64
    } else {
        (sorted[n / 2 - 1] + sorted[n / 2]) as f64 / 2.0
    }
}

/// 검색 결과(관련도순) → 쇼핑몰별 가격 옵션 (가격 오름차순, 최대 `max`개).
///
/// 쇼핑몰마다 관련도가 가장 높은 상품 1개를 고르고, 3곳 이상이면 중앙값에서 크게 벗어난
/// 가격(다른 규격·부속품일 가능성)을 제외한다.
pub fn mall_price_options(items: &[ShopItem], max: usize) -> Vec<PriceOption> {
    let mut picked: Vec<(String, &ShopItem, i64)> = Vec::new();
    for it in items {
        if it.product_type.is_some_and(|t| !(1..=3).contains(&t)) {
            continue;
        }
        let Some(price) = it.lprice else { continue };
        let label = mall_label(it.mall_name.trim());
        if label.is_empty() || clean_title(&it.title).is_empty() {
            continue;
        }
        let key = mall_key(&label);
        if picked.iter().any(|(l, _, _)| mall_key(l) == key) {
            continue; // 이 쇼핑몰은 더 관련도 높은 상품을 이미 골랐다
        }
        picked.push((label, it, price));
    }
    if picked.len() >= 3 {
        let mut prices: Vec<i64> = picked.iter().map(|(_, _, p)| *p).collect();
        prices.sort_unstable();
        let mid = median(&prices);
        picked.retain(|(_, _, p)| {
            let r = *p as f64 / mid;
            (OUTLIER_LOW_RATIO..=OUTLIER_HIGH_RATIO).contains(&r)
        });
    }
    picked.sort_by_key(|(_, _, p)| *p);
    picked.truncate(max);
    picked
        .into_iter()
        .map(|(label, it, price)| PriceOption {
            channel: PRICE_CHANNELS[0].into(),
            store_name: truncate_chars(&label, 120),
            product_name: truncate_chars(&clean_title(&it.title), 200),
            price_krw: Some(price),
            price_display: format_krw(price),
            distance_or_delivery: None,
            url: Some(it.link.clone()).filter(|l| !l.is_empty()),
            note: Some(NAVER_SHOPPING_NOTE.into()),
        })
        .collect()
}

/// 검색어: LLM 이 정한 비교 규격(첫 쇼핑몰 옵션의 품목명)을 우선 쓰고, 없으면 재료명. 태그 제거·50자 제한.
pub fn shopping_query(spec: Option<&str>, ingredient_name: &str) -> String {
    let base = spec
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| ingredient_name.trim());
    let q = clean_title(base);
    truncate_chars(&q, 50)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn item(title: &str, mall: &str, price: i64, ty: i64) -> ShopItem {
        ShopItem {
            title: title.into(),
            link: format!("https://example.com/{mall}"),
            lprice: Some(price),
            mall_name: mall.into(),
            product_type: Some(ty),
        }
    }

    #[test]
    fn krw_format() {
        assert_eq!(format_krw(0), "0원");
        assert_eq!(format_krw(980), "980원");
        assert_eq!(format_krw(1980), "1,980원");
        assert_eq!(format_krw(1234567), "1,234,567원");
    }

    #[test]
    fn title_cleanup() {
        assert_eq!(
            clean_title("풀무원 <b>국산콩</b>  두부 &amp; 300g"),
            "풀무원 국산콩 두부 & 300g"
        );
    }

    #[test]
    fn picks_most_relevant_per_mall_and_sorts_by_price() {
        let items = vec![
            item("<b>두부</b> 300g", "쿠팡", 2100, 2),
            item("두부 300g 2개", "쿠팡", 1500, 2), // 같은 몰의 덜 관련된 상품은 무시
            item("두부 300g", "네이버", 1980, 1),
            item("두부 300g", "컬리", 2690, 2),
            item("중고 두부", "당근", 100, 4), // 중고 유형 제외
            item("두부 300g", "SSG.COM", 2480, 3),
        ];
        let opts = mall_price_options(&items, 6);
        let stores: Vec<&str> = opts.iter().map(|o| o.store_name.as_str()).collect();
        assert_eq!(stores, vec!["네이버 가격비교", "쿠팡", "SSG.COM", "컬리"]);
        assert_eq!(opts[1].price_krw, Some(2100));
        assert_eq!(opts[1].product_name, "두부 300g");
        assert_eq!(opts[0].price_display, "1,980원");
        assert!(opts.iter().all(|o| o.channel == "ONLINE_SHOPPING"));
        assert!(
            opts.iter()
                .all(|o| o.note.as_deref() == Some(NAVER_SHOPPING_NOTE))
        );
    }

    #[test]
    fn drops_price_outliers_and_caps() {
        let items = vec![
            item("두부", "A", 2000, 2),
            item("두부", "B", 2200, 2),
            item("두부", "C", 2400, 2),
            item("두부 대용량 3kg", "D", 19000, 2),
            item("두부 맛보기", "E", 300, 2),
        ];
        let opts = mall_price_options(&items, 2);
        let stores: Vec<&str> = opts.iter().map(|o| o.store_name.as_str()).collect();
        assert_eq!(stores, vec!["A", "B"]);
    }

    #[test]
    fn query_prefers_spec() {
        assert_eq!(
            shopping_query(Some(" 국산콩 찌개두부 300g "), "두부"),
            "국산콩 찌개두부 300g"
        );
        assert_eq!(shopping_query(Some(""), "대파"), "대파");
        assert_eq!(shopping_query(None, "대파"), "대파");
    }
}
