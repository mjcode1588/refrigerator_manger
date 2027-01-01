"""Phase 268: 고른 요리의 레시피 링크 찾기 (Rust `server/src/ai/links.rs` 와 같은 규칙).

전에는 메뉴를 고르기 **전에** 후보 앞쪽 5개 이름으로 검색했다. 모델은 후보 12개에서 2~3개를
고르므로 검색이 고른 요리를 자주 비껴갔고, 링크는 비어 만개의레시피 검색 페이지로 채워졌다.
이제 후보가 보이는 요청은 검색 없이 메뉴를 고르고, 검증·정책·채우기가 끝난 **마지막 메뉴
제목**으로 한 번만 검색한다(그래프의 `attach_links` 노드).

이 파일에는 LLM·네트워크 호출이 없다(검색은 호출한 쪽이 `search` 콜러블로 넣는다).

- 질의(`picked_links_prompt`): 요리 제목만 싣는다(재고·요청 글·지역은 싣지 않는다).
- 답 읽기(`match_links`): 답 글을 줄마다 읽어 줄의 **이름 칸**(첫 구분 글자·주소 앞의 글)이 메뉴의
  이름과 같은 줄(또는 그 제목 아래 줄)의 주소를 그 메뉴에 붙인다. 이름이 들어 있기만 한 줄은
  받지 않는다(`돼지고기김치찌개` 줄은 `김치찌개` 의 줄이 아니다). 모델이 주소를 옮겨 적는 데 기대지
  않는다 — 같은 답이면 언제나 같은 결과다.
- 주소 검사: 기존 규칙(`menu_agent.sanitize_recipe_url` — https, 호스트 형식, 500자)에 더해
  호스트가 알려진 레시피 사이트(`LINK_RECIPE_HOSTS` — 정확한 호스트)이거나 그 검색이 실제로 가져온
  출처 주소의 호스트여야 한다(출처 **제목**은 보지 않는다). 443 이 아닌 포트, 돌려보내기 모양
  (값이 주소인 쿼리), 검색·목록 페이지는 받지 않는다. 유튜브 주소는 영상 칸으로 간다(확인은 기존
  oEmbed 단계 — 워커는 Rust 가 한다).
- 실제 요리 목록으로 대신 만든 메뉴(`menu_graph.is_catalog_fallback_menu`)는 출처 표기
  (`만개의레시피 검색`)를 그대로 둔다 — 앱이 그 표기로 대신 만든 메뉴를 알아본다. 그 메뉴에는
  만개의레시피 주소만 붙인다(버튼 글 `만개의레시피에서 레시피 찾기`가 거짓이 되지 않게).
- 기억(`LinkCache`): 목록의 요리 제목 → 찾은 레시피 주소(24시간, 500개). 목록에 없는 제목, 출처
  주소 덕분에만 받은 호스트의 주소는 기억하지 않는다. 가구·재고·요청 글은 담지 않는다.
"""

from __future__ import annotations

import re
import threading
import time
from collections.abc import Callable, Sequence
from dataclasses import dataclass
from typing import Any

from app.schemas.menu_recommendation import RecommendedMenu
from app.services import dish_catalog
from app.services import ingredient_match as im

# 찾은 주소를 기억하는 시간(초)·기억하는 요리 수 상한
LINK_CACHE_TTL_SECONDS = 24 * 60 * 60
LINK_CACHE_MAX_ENTRIES = 500
# 한 번의 검색에 싣는 제목 수 상한, 제목 하나의 글자 수 상한
LINK_MAX_TITLES = 5
LINK_TITLE_MAX_CHARS = 40
# 남은 시간이 이보다 짧으면 검색하지 않는다(메뉴는 이미 있다 — 링크 때문에 실패시키지 않는다)
LINK_SEARCH_MIN_SECONDS = 12

PICKED_LINKS_PROMPT_HEAD = "다음 요리의 레시피 페이지를 찾아 주세요: "
PICKED_LINKS_PROMPT_TAIL = (
    ". 요리마다 실제 한국어 레시피 페이지 URL(만개의레시피 등) 하나와, 있으면 한국어 유튜브 "
    "레시피 영상 URL 하나를 찾아 한 줄에 하나씩 `요리 이름 | 레시피 URL | 유튜브 URL` 형식으로만 "
    "답하세요. 목록에 없는 요리는 추가하지 마세요."
)

LINK_SOURCE_10000RECIPE = "만개의레시피"
LINK_SOURCE_WEB = "웹 레시피"
SEARCH_LINK_SOURCE = "만개의레시피 검색"  # menu_graph.CATALOG_FALLBACK_RECIPE_SOURCE
_SEARCH_LINK_PREFIX = "https://www.10000recipe.com/recipe/list.html?q="

# 알려진 한국어 레시피 사이트 — **정확한 호스트**만(넓은 꼬리 맞춤은 하지 않는다: `naver.com` 으로
# 끝난다고 받으면 `link.naver.com` 같은 돌려보내기 주소도 들어온다). `*.` 으로 시작하는 항목은 그
# 앞에 마디가 정확히 하나인 호스트다(`이름.tistory.com` — `www` 는 아니다).
LINK_RECIPE_HOSTS: tuple[str, ...] = (
    "www.10000recipe.com",
    "m.10000recipe.com",
    "10000recipe.com",
    "blog.naver.com",
    "m.blog.naver.com",
    "post.naver.com",
    "m.post.naver.com",
    "terms.naver.com",
    "*.tistory.com",
    "brunch.co.kr",
    "haemukja.com",
    "www.haemukja.com",
    "wtable.co.kr",
    "www.wtable.co.kr",
    "cookpad.com",
    "www.sempio.com",
    "www.ottogi.co.kr",
    "www.cj.co.kr",
    "www.maangchi.com",
)
# 만개의레시피 호스트(대신 만든 메뉴에는 이 호스트의 주소만 붙인다)
LINK_10000RECIPE_HOSTS: tuple[str, ...] = (
    "www.10000recipe.com",
    "m.10000recipe.com",
    "10000recipe.com",
)
# Gemini 검색 출처의 돌려보내기 주소 호스트. 며칠 뒤 만료되는 주소라 결과에 붙이지 않는다.
GROUNDING_REDIRECT_HOST = "vertexaisearch.cloud.google.com"
# 어떤 경우에도 받지 않는 호스트(돌려보내기 주소) — 검색 출처에 있어도 받지 않는다
LINK_REJECT_HOSTS: tuple[str, ...] = (
    "link.naver.com",
    "cr.naver.com",
    GROUNDING_REDIRECT_HOST,
)
# 검색 페이지의 쿼리 이름(이 이름이 있는 주소는 레시피 페이지가 아니다)
LINK_SEARCH_QUERY_KEYS: tuple[str, ...] = ("q", "query", "keyword", "search", "search_query")
# 이름 칸 끝에 붙어도 같은 요리로 보는 말(정규화한 것): `김치찌개 레시피`, `김치찌개 만드는 법`
LINK_NAME_SUFFIXES: tuple[str, ...] = ("레시피", "만드는법", "만들기", "황금레시피", "요리법")

# 주소에 올 수 없는 글자(`menu_agent._is_forbidden_url_char` 와 같은 표)와 글 속 구분 글자에서
# 끊는다 — Rust 와 같은 글자 집합(`\s` 는 언어마다 다르다). 전각·한중일 문장 부호
# (`｜（）「」『』〈〉《》【】，。、`)에서도 끊는다(`A ｜ 주소｜주소` 는 주소 두 개다).
_URL_RE = re.compile(
    "https?://[^\\x00-\\x20\\x7f-\\xa0\\u1680\\u2000-\\u200f\\u2028-\\u202f\\u205f-\\u206f"
    "\\u3000\\ufeff<>\"'`|\\]\\)\\\\"
    "\\uff5c\\uff08\\uff09\\u300c\\u300d\\u300e\\u300f\\u3008\\u3009\\u300a\\u300b\\u3010\\u3011"
    "\\uff0c\\u3002\\u3001]+",
    re.IGNORECASE,
)
_URL_TRAILING = ".,;:!?*~"
# 제목 줄 아래의 주소 줄에 붙는 말(긴 말부터). 주소를 뺀 글이 이 말들뿐인 줄만 바로 앞 메뉴의 줄로
# 본다 — 다른 글(목록에 없는 요리 이름일 수 있다)이 있으면 어느 메뉴의 줄도 아니다.
LINK_LABEL_WORDS: tuple[str, ...] = (
    "만개의레시피",
    "youtube",
    "recipe",
    "레시피",
    "유튜브",
    "블로그",
    "video",
    "link",
    "영상",
    "링크",
    "주소",
    "참고",
    "출처",
    "url",
)

LINK_COUNT_KEYS = ("searched", "cached", "attached", "skipped_quota")


@dataclass(frozen=True)
class LinkHit:
    """한 메뉴에 붙일 주소. `youtube_url` 은 표준 시청 주소."""

    recipe_url: str | None = None
    youtube_url: str | None = None

    def is_empty(self) -> bool:
        return self.recipe_url is None and self.youtube_url is None


def query_title(title: str) -> str:
    """질의에 싣는 제목 하나: 공백을 한 칸으로 줄이고 `LINK_TITLE_MAX_CHARS`자까지만."""
    return " ".join(title.split())[:LINK_TITLE_MAX_CHARS]


def picked_links_prompt(titles: Sequence[str]) -> str:
    """고른 요리 제목으로 만든 검색 질의(제목은 `LINK_MAX_TITLES`개까지, 쉼표로 잇는다)."""
    names = ", ".join(query_title(t) for t in list(titles)[:LINK_MAX_TITLES])
    return f"{PICKED_LINKS_PROMPT_HEAD}{names}{PICKED_LINKS_PROMPT_TAIL}"


def is_search_link(url: str) -> bool:
    return url.startswith(_SEARCH_LINK_PREFIX)


def needs_link(menu: RecommendedMenu) -> bool:
    """이 메뉴의 레시피 링크를 찾아야 하는지 — 링크가 없거나 만개의레시피 검색 페이지 링크일 때."""
    if menu.recipe_url is None:
        return True
    return menu.recipe_source == SEARCH_LINK_SOURCE and is_search_link(menu.recipe_url)


def url_host(url: str) -> str | None:
    """Rust `url_host` 와 같은 글자 처리(소문자 호스트, 포트·사용자 정보 제외)."""
    _, sep, rest = url.partition(":")
    if not sep or not rest.startswith("//"):
        return None
    netloc = re.split(r"[/?#]", rest[2:], maxsplit=1)[0]
    hostport = netloc.rsplit("@", 1)[-1]
    if hostport.startswith("["):
        host = hostport[1:].split("]", 1)[0]
    else:
        host = hostport.split(":", 1)[0]
    return host.lower()


def _url_parts(url: str) -> tuple[str, str, str]:
    """주소의 (권한부, 경로, 쿼리) — `#` 뒤는 버린다."""
    rest = url.partition("://")[2].split("#", 1)[0]
    cut = len(rest)
    for mark in "/?":
        found = rest.find(mark)
        if found != -1:
            cut = min(cut, found)
    path, _, query = rest[cut:].partition("?")
    return rest[:cut], path, query


def builtin_recipe_host(host: str) -> bool:
    """알려진 레시피 사이트의 호스트인지(`LINK_RECIPE_HOSTS` — 정확한 호스트, `*.` 항목은 마디
    하나)."""
    for entry in LINK_RECIPE_HOSTS:
        if entry.startswith("*."):
            tail = entry[1:]
            if host.endswith(tail):
                label = host[: -len(tail)]
                if label and "." not in label and label != "www":
                    return True
        elif host == entry:
            return True
    return False


def is_10000recipe_url(url: str) -> bool:
    return url_host(url) in LINK_10000RECIPE_HOSTS


def is_cacheable_link(url: str) -> bool:
    """기억해도 되는 주소인지 — 알려진 레시피 사이트의 주소만(그 검색의 출처에 있었다는 이유로만
    받은 호스트의 주소는 그 요청에만 쓴다)."""
    host = url_host(url)
    return host is not None and builtin_recipe_host(host)


def recipe_source_for(url: str) -> str:
    """붙인 주소의 출처 표기: 만개의레시피 호스트면 `만개의레시피`, 아니면 `웹 레시피`."""
    return LINK_SOURCE_10000RECIPE if is_10000recipe_url(url) else LINK_SOURCE_WEB


def squash(text: str) -> str:
    """글자·숫자만 남긴 소문자(괄호 글은 지우지 않는다 — `[제목](주소)` 에서 제목을 잃지 않게)."""
    return "".join(c for c in text.lower() if im.is_rust_alphanumeric(c))


def _normalize_title(title: str) -> str:
    from app.services import menu_graph

    return menu_graph.normalize_title(title)


def link_keys(title: str) -> list[str]:
    """답 글에서 이 메뉴를 찾을 때 쓰는 이름들(정규화한 것): 메뉴 제목, 목록의 바탕 요리 제목과
    그 다른 이름."""
    keys: list[str] = []

    def add(key: str) -> None:
        if len(key) >= 2 and key not in keys:
            keys.append(key)

    add(_normalize_title(title))
    base = dish_catalog.in_catalog_or_none(title)
    if base is not None:
        cat = dish_catalog.catalog()
        add(_normalize_title(base))
        index = cat.by_key.get(_normalize_title(base))
        if index is not None:
            for alias in cat.dishes[index].aliases:
                add(_normalize_title(alias))
    return keys


def cache_key(title: str) -> str | None:
    """기억에 쓰는 키: 목록의 요리면 그 바탕 요리의 정규화한 제목, 아니면 None(기억하지 않는다)."""
    base = dish_catalog.in_catalog_or_none(title)
    return _normalize_title(base) if base is not None else None


def _host_base(host: str) -> str:
    """앞의 `www.`·`m.` 하나를 뗀 호스트(떼고도 점이 남을 때만)."""
    for prefix in ("www.", "m."):
        rest = host[len(prefix) :]
        if host.startswith(prefix) and "." in rest:
            return rest
    return host


def trusted_hosts(grounding_urls: Sequence[str]) -> list[str]:
    """이 검색에서 **더** 받아들이는 호스트: 그 검색이 실제로 가져온 출처 주소의 호스트(앞의
    `www.`·`m.` 은 뗀다 — 그 호스트와 `www.`·`m.` 붙인 것만 받는다). 돌려보내기 주소의 호스트는
    넣지 않는다. 출처 제목(`web.title`)은 보지 않는다 — 페이지가 정하는 글이라 믿을 수 없다."""
    from app.services.menu_agent import sanitize_url

    hosts: list[str] = []
    for raw in grounding_urls:
        url = sanitize_url(str(raw))
        host = url_host(url) if url else None
        if not host or host in LINK_REJECT_HOSTS:
            continue
        base = _host_base(host)
        if base not in hosts:
            hosts.append(base)
    return hosts


def _host_trusted(host: str, trusted: Sequence[str]) -> bool:
    if host in LINK_REJECT_HOSTS:
        return False
    return builtin_recipe_host(host) or _host_base(host) in trusted


_RECIPE_10000_PATH = re.compile(r"/recipe/[0-9]+/?")


def _looks_like_url(value: str) -> bool:
    """쿼리 값이 주소 모양인지(돌려보내기 주소: `?url=https%3A%2F%2F…`)."""
    text = value.lower()
    for _ in range(3):
        text = text.replace("%25", "%")
    text = text.replace("%3a", ":").replace("%2f", "/")
    return text.startswith(("http:", "https:", "//")) or "://" in text


def _recipe_page_ok(url: str, host: str) -> bool:
    """레시피 링크로 붙여도 되는 주소 모양인지: 포트는 없거나 443, 만개의레시피는
    `/recipe/<숫자>` 만, 그 밖의 사이트는 검색·목록 페이지가 아니고, 값이 주소인 쿼리가 없다."""
    netloc, path, query = _url_parts(url)
    _, colon, port = netloc.rsplit("@", 1)[-1].partition(":")
    if colon and port != "443":
        return False
    if host in LINK_10000RECIPE_HOSTS:
        if _RECIPE_10000_PATH.fullmatch(path) is None:
            return False
    else:
        low = path.lower()
        if "/search" in low or "list.html" in low:
            return False
    for pair in re.split("[&;]", query):
        key, _, value = pair.partition("=")
        if key.lower() in LINK_SEARCH_QUERY_KEYS or _looks_like_url(value):
            return False
    return True


def _classify_url(raw: str, trusted: Sequence[str]) -> LinkHit:
    """답 글의 주소 하나를 레시피 주소·유튜브 주소 가운데 하나로 분류한다(받을 수 없으면 빈 것)."""
    from app.services.menu_agent import (
        canonical_youtube_watch_url,
        extract_youtube_video_id,
        sanitize_recipe_url,
    )

    trimmed = raw.rstrip(_URL_TRAILING)
    video_id = extract_youtube_video_id(trimmed)
    if video_id is not None:
        return LinkHit(youtube_url=canonical_youtube_watch_url(video_id))
    url = sanitize_recipe_url(trimmed)
    if url is None:
        return LinkHit()
    host = url_host(url)
    if host is not None and _host_trusted(host, trusted) and _recipe_page_ok(url, host):
        return LinkHit(recipe_url=url)
    return LinkHit()


def _without_labels(squashed: str) -> str:
    """정규화한 글에서 주소 줄에 붙는 말(`LINK_LABEL_WORDS`)을 뺀 나머지."""
    for word in LINK_LABEL_WORDS:
        squashed = squashed.replace(word, "")
    return squashed


# 이름 칸 앞에서 떼는 글자(공백·표 세로줄·글머리표·머리표) — Rust 와 같은 글자 집합
_LEAD_CHARS = " \t\u00a0\u3000|\uff5c-\u2013\u2014*+\u2022\u00b7>#:\uff1a"
# 이름 칸을 끝내는 글자·글(주소의 시작도 끝낸다)
_CELL_END_CHARS = "|\uff5c:\uff1a"
_CELL_END_DASHES = (" - ", " \u2013 ", " \u2014 ")


def _ascii_digit(char: str) -> bool:
    return "0" <= char <= "9"


def _numbering_end(text: str, start: int) -> int:
    """`start` 에서 시작하는 번호(`1.`·`2)`·`(3)`·`①`·표의 번호 칸 `4 |`)의 끝. 번호가 아니면
    `start`."""
    size = len(text)
    if start >= size:
        return start
    if "\u2460" <= text[start] <= "\u2473":
        return start + 1
    paren = text[start] == "("
    first = start + 1 if paren else start
    end = first
    while end < size and end - first < 3 and _ascii_digit(text[end]):
        end += 1
    if end == first:
        return start
    if paren:
        return end + 1 if end < size and text[end] == ")" else start
    if end < size and text[end] in ".)" and not (end + 1 < size and _ascii_digit(text[end + 1])):
        return end + 1
    gap = end
    while gap < size and text[gap] in " \t":
        gap += 1
    if gap < size and text[gap] in "|\uff5c":
        return gap
    return start


def _name_cell(text: str, url_start: int | None) -> str:
    """줄의 이름 칸: 앞의 글머리표·번호를 떼고, 첫 구분 글자(`|`·`｜`·`:`·` - `)나 주소 앞까지."""
    size = len(text)
    begin = 0
    while True:
        while begin < size and text[begin] in _LEAD_CHARS:
            begin += 1
        after = _numbering_end(text, begin)
        if after == begin:
            break
        begin = after
    end = size
    if url_start is not None and url_start >= begin:
        end = url_start
    for index in range(begin, end):
        if text[index] in _CELL_END_CHARS:
            end = index
            break
    for dash in _CELL_END_DASHES:
        found = text.find(dash, begin, end)
        if found != -1:
            end = found
    return text[begin:end]


def _name_matches(name: str, key: str) -> bool:
    return name == key or any(name == key + suffix for suffix in LINK_NAME_SUFFIXES)


def _match_name(names: Sequence[str], keys: Sequence[Sequence[str]]) -> int | None:
    """이름 칸이 가리키는 메뉴: 이름이 그 메뉴의 이름 가운데 하나와 **같아야** 한다(들어 있는
    것으로는 안 된다). 자기 제목과 같은 메뉴가 먼저고, 없으면 바탕 요리·다른 이름이 같은 첫 메뉴."""
    first: int | None = None
    for index, menu_keys in enumerate(keys):
        for position, key in enumerate(menu_keys):
            if any(_name_matches(name, key) for name in names):
                if position == 0:
                    return index
                if first is None:
                    first = index
                break
    return first


def match_links(titles: Sequence[str], text: str, trusted: Sequence[str]) -> list[LinkHit]:
    """답 글을 읽어 제목마다 붙일 주소를 돌려준다(`titles` 와 같은 순서·길이).

    줄마다 **이름 칸**(`_name_cell` — 글머리표·번호를 뗀 뒤 첫 `|`·`｜`·`:`·` - `·주소 앞까지의 글.
    주소로 시작하는 줄은 마지막 주소 뒤의 글)을 본다.
    - 이름 칸(정규화한 것, 괄호 글을 뺀 것)이 어느 메뉴의 이름(`link_keys`)과 같거나 그 이름에
      `레시피`·`만드는 법` 같은 말(`LINK_NAME_SUFFIXES`)만 붙은 것이면 그 메뉴의 줄이다. 이름이 들어
      있기만 한 줄은 아니다 — `돼지고기김치찌개` 줄은 `김치찌개` 의 줄이 아니고 `순두부찌개` 줄은
      `두부` 의 줄이 아니다.
    - 이름 칸이 비었거나 `레시피`·`영상` 같은 말뿐인 줄의 주소는 바로 앞에서 정해진 메뉴의 것이다
      (제목 줄 아래에 주소를 적는 답).
    - 그 밖의 글이 이름 칸에 있는 줄(목록에 없는 요리일 수 있다)은 어느 메뉴의 줄도 아니고, 그
      뒤의 이름 없는 줄도 같다.
    메뉴마다 처음 나온 레시피 주소·유튜브 주소 하나씩만 쓴다."""
    keys = [link_keys(t) for t in titles]
    recipes: list[str | None] = [None] * len(keys)
    videos: list[str | None] = [None] * len(keys)
    current: int | None = None
    for line in text.split("\n"):
        line = line.removesuffix("\r")
        urls = list(_URL_RE.finditer(line))
        cell = _name_cell(line, urls[0].start() if urls else None)
        if urls and not squash(cell):
            # 주소로 시작하는 줄: 마지막 주소 뒤의 글이 이름 칸이다
            cell = _name_cell(line[urls[-1].end() :], None)
        name = squash(cell)
        names = [name] if name else []
        bare = _normalize_title(cell)
        if bare and bare != name:
            names.append(bare)
        found = _match_name(names, keys)
        if found is not None:
            current = found
        elif _without_labels(name):
            # 다른 이름이 적힌 줄(목록에 없는 요리일 수 있다) — 앞 메뉴의 줄이 아니다
            current = None
        if current is None:
            continue
        for match in urls:
            link = _classify_url(match.group(0), trusted)
            if recipes[current] is None and link.recipe_url is not None:
                recipes[current] = link.recipe_url
            if videos[current] is None and link.youtube_url is not None:
                videos[current] = link.youtube_url
    return [LinkHit(r, v) for r, v in zip(recipes, videos, strict=True)]


def _is_catalog_fallback_menu(menu: RecommendedMenu) -> bool:
    from app.services import menu_graph

    return menu_graph.is_catalog_fallback_menu(menu)


def apply_hit(menu: RecommendedMenu, hit: LinkHit) -> tuple[RecommendedMenu, bool, bool]:
    """찾은 주소를 메뉴에 붙인다. 레시피 링크는 `needs_link` 인 메뉴에만, 유튜브 주소는 영상이 없는
    메뉴에만 붙인다. (메뉴, 레시피 링크를 붙였는지, 유튜브 주소를 붙였는지)를 돌려준다.

    실제 요리 목록으로 대신 만든 메뉴(`is_catalog_fallback_menu` — 바꾸기 **전에** 본다)는 출처
    표기(`만개의레시피 검색`)를 그대로 둔다 — 앱이 그 표기와 요약 글로 대신 만든 메뉴를 알아보고
    `레시피에서 확인` 표시·안내·`만개의레시피에서 레시피 찾기` 버튼을 보인다. 그 메뉴에는
    만개의레시피 주소만 붙인다(버튼 글이 거짓이 되지 않게). 다른 사이트의 주소면 검색 페이지
    링크를 그대로 둔다."""
    fallback = _is_catalog_fallback_menu(menu)
    update: dict[str, Any] = {}
    if hit.recipe_url is not None and needs_link(menu):
        if not fallback:
            update["recipe_url"] = hit.recipe_url
            update["recipe_source"] = recipe_source_for(hit.recipe_url)
        elif is_10000recipe_url(hit.recipe_url):
            update["recipe_url"] = hit.recipe_url
    youtube = (
        hit.youtube_url is not None and menu.youtube_url is None and menu.youtube_video_id is None
    )
    if youtube:
        update["youtube_url"] = hit.youtube_url
    if not update:
        return menu, False, False
    return menu.model_copy(update=update), "recipe_url" in update, youtube


class LinkCache:
    """목록의 요리 제목 → 찾은 주소를 프로세스 안에서 기억한다(요청 사이에 공유). 요리 제목(목록의
    말)과 공개 웹 주소만 담는다. 시계는 테스트에서 바꿀 수 있다."""

    def __init__(self, clock: Callable[[], float] = time.monotonic) -> None:
        self._clock = clock
        self._entries: dict[str, tuple[float, LinkHit]] = {}
        self._lock = threading.Lock()

    def get(self, key: str) -> LinkHit | None:
        now = self._clock()
        with self._lock:
            entry = self._entries.get(key)
            if entry is None:
                return None
            if now - entry[0] < LINK_CACHE_TTL_SECONDS:
                return entry[1]
            del self._entries[key]
            return None

    def put(self, key: str, hit: LinkHit) -> None:
        """찾은 주소를 기억한다(빈 결과는 기억하지 않는다). 상한을 넘으면 지난 것, 그래도 넘으면
        가장 오래된 것부터 지운다."""
        if hit.is_empty():
            return
        now = self._clock()
        with self._lock:
            self._entries[key] = (now, hit)
            if len(self._entries) > LINK_CACHE_MAX_ENTRIES:
                self._entries = {
                    k: v for k, v in self._entries.items() if now - v[0] < LINK_CACHE_TTL_SECONDS
                }
            while len(self._entries) > LINK_CACHE_MAX_ENTRIES:
                oldest = min(self._entries.items(), key=lambda kv: (kv[1][0], kv[0]))[0]
                del self._entries[oldest]

    def clear(self) -> None:
        with self._lock:
            self._entries.clear()

    def __len__(self) -> int:
        with self._lock:
            return len(self._entries)


# 프로세스 전역 기억(워커 한 프로세스에 하나)
LINK_CACHE = LinkCache()

@dataclass(frozen=True)
class LinkSearchResult:
    """검색 한 번의 결과. `text` 가 None 이면 호출은 보냈지만 답을 받지 못한 것이다."""

    text: str | None
    grounding_urls: Sequence[str] = ()


# 검색 콜러블: 질의 → 결과, 또는 None(호출을 **보내지 않았다** — 경로·한도·예약에서 막힘)
LinkSearch = Callable[[str], "LinkSearchResult | None"]

QUOTA_OK = "ok"
QUOTA_LOW = "low"
QUOTA_EXHAUSTED = "exhausted"
QUOTA_OFF = "off"


def empty_counts() -> dict[str, int]:
    return dict.fromkeys(LINK_COUNT_KEYS, 0)


def attach_links(
    menus: Sequence[RecommendedMenu],
    *,
    cache: LinkCache,
    search: LinkSearch | None,
    quota_state: Callable[[], str] | None = None,
) -> tuple[list[RecommendedMenu], dict[str, int], list[int], bool]:
    """마지막 메뉴의 제목으로 레시피 링크를 찾아 붙인다(Rust `attach_recipe_links` 와 같은 순서).

    - 링크가 비었거나 검색 페이지인 메뉴만 본다(`needs_link`). 대신 만들거나 채운 메뉴도 같다
      (붙이는 규칙은 `apply_hit` — 출처 표기는 그대로, 만개의레시피 주소만).
    - 목록의 요리는 `cache` 를 먼저 본다(기억해 둔 것이 있으면 붙이지 못해도 다시 검색하지 않는다).
      남은 제목이 있고 `search` 가 있으면 그 제목들만 실은 질의로 검색을 **한 번** 한다.
      `quota_state()` 가 `ok` 가 아니면 검색하지 않는다.
    - 답 글의 주소는 `match_links` 로 제목에 맞춰 붙이고, 목록의 요리에서 찾은 레시피 주소를
      기억한다 — 알려진 레시피 사이트의 주소만(`is_cacheable_link`). 유튜브 주소는 여기서 확인하지
      않으므로 기억하지 않는다. 찾지 못한 것은 기억하지 않는다.
    - `searched` 는 검색 호출을 실제로 보낸 때만 센다.

    (메뉴, 수치, 유튜브 주소를 붙인 메뉴의 위치, 검색 한도가 끝나 건너뛰었는지)를 돌려준다.
    `search` 가 None 이면(이미 고르기 전에 검색한 실행) 기억만 쓴다."""
    out = list(menus)
    counts = empty_counts()
    youtube_touched: list[int] = []
    pending: list[int] = []
    exhausted = False

    for index, menu in enumerate(out):
        if not needs_link(menu):
            continue
        key = cache_key(menu.title)
        hit = cache.get(key) if key is not None else None
        if hit is None:
            pending.append(index)
            continue
        out[index], recipe, youtube = apply_hit(menu, hit)
        counts["cached"] += 1
        counts["attached"] += int(recipe)
        if youtube:
            youtube_touched.append(index)
    pending = pending[:LINK_MAX_TITLES]
    if not pending or search is None:
        return out, counts, youtube_touched, exhausted
    state = quota_state() if quota_state is not None else QUOTA_OK
    if state == QUOTA_EXHAUSTED:
        counts["skipped_quota"] = len(pending)
        return out, counts, youtube_touched, True
    if state == QUOTA_LOW:
        counts["skipped_quota"] = len(pending)
        return out, counts, youtube_touched, exhausted
    if state != QUOTA_OK:
        return out, counts, youtube_touched, exhausted
    titles = [out[i].title for i in pending]
    found = search(picked_links_prompt(titles))
    if found is None:
        return out, counts, youtube_touched, exhausted
    counts["searched"] = len(titles)
    if found.text is None:
        return out, counts, youtube_touched, exhausted
    hits = match_links(titles, found.text, trusted_hosts(found.grounding_urls))
    for index, hit in zip(pending, hits, strict=True):
        menu = out[index]
        out[index], recipe, youtube = apply_hit(menu, hit)
        counts["attached"] += int(recipe)
        if youtube:
            youtube_touched.append(index)
        key = cache_key(menu.title)
        if key is not None and hit.recipe_url is not None and is_cacheable_link(hit.recipe_url):
            cache.put(key, LinkHit(recipe_url=hit.recipe_url))
    return out, counts, youtube_touched, exhausted
