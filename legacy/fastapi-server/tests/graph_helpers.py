"""Phase 268: 그래프 테스트 도우미.

DeepAgents 총괄 에이전트(`deep` 등급)와 그 자리(`invoke_supervisor`)를 지운 뒤에도, 그래프 규칙
(검증·정책·다시 만들기·정렬·채우기·이유 줄)을 보는 옛 테스트는 "가짜 총괄 에이전트"
(`.invoke(payload, config)` → `{"structured_response": 출력}`)를 가짜 모델로 쓴다. 이 도우미가
그 객체를 그래프의 유일한 생성 자리(`generate_for_tier`)에 끼운다.
"""

from __future__ import annotations

from typing import Any

from app.core.config import settings
from app.schemas.menu_recommendation import MenuRecommendationAgentOutput
from app.services import menu_agent


def parse_supervisor_result(result: dict[str, Any]) -> MenuRecommendationAgentOutput:
    """`structured_response`(또는 마지막 메시지의 JSON)를 출력으로 읽는다."""
    structured = result.get("structured_response")
    if isinstance(structured, MenuRecommendationAgentOutput):
        return structured
    if isinstance(structured, dict):
        return MenuRecommendationAgentOutput.model_validate(structured)
    messages = result.get("messages") or []
    if not messages:
        raise ValueError("Supervisor returned neither structured_response nor messages.")
    last = messages[-1]
    content = last.get("content") if isinstance(last, dict) else getattr(last, "content", "")
    if isinstance(content, list):
        content = "\n".join(p.get("text", "") for p in content if isinstance(p, dict))
    return MenuRecommendationAgentOutput.model_validate_json(str(content))


def supervisor_generator(supervisor: Any, recursion_limit: int | None = None) -> Any:
    """가짜 총괄 에이전트 → `generate_for_tier(tier, build_prompt)`. 프롬프트는 옛 호출과 같다
    (`build_prompt(True)` — 검색 글 없이 검색 규칙을 싣는 글)."""
    limit = recursion_limit if recursion_limit is not None else settings.ai_menu_recursion_limit

    def generate(_tier: str, build_prompt: Any) -> MenuRecommendationAgentOutput:
        result = supervisor.invoke(
            {"messages": [{"role": "user", "content": build_prompt(True)}]},
            config={"recursion_limit": limit},
        )
        return parse_supervisor_result(result)

    return generate


def graph_from_supervisor(
    supervisor: Any = None, *, recursion_limit: int | None = None, **kwargs: Any
) -> Any:
    """`menu_agent.build_menu_graph` 를 가짜 총괄 에이전트로 만든다. `generate_for_tier` 를 따로
    주면 그것을 쓴다(그때 `supervisor` 는 쓰이지 않는다)."""
    if "generate_for_tier" not in kwargs:
        kwargs["generate_for_tier"] = supervisor_generator(supervisor, recursion_limit)
    return menu_agent.build_menu_graph(**kwargs)


class _CallbackLlm:
    """옛 테스트가 `captured["llm"].callbacks[0].on_llm_end(...)` 로 사용량을 알리던 자리의 대역 —
    받은 메시지를 구조화 호출의 `on_message` 로 넘긴다(사용량은 `SYNTHESIS` 로 기록된다)."""

    def __init__(self) -> None:
        self.on_message: Any = None
        self.callbacks = [self]

    def on_llm_end(self, response: Any, **_kwargs: Any) -> None:
        for generations in getattr(response, "generations", []) or []:
            for gen in generations:
                if self.on_message is not None:
                    self.on_message(getattr(gen, "message", None))


def install_fake_model(monkeypatch: Any, build: Any, *, tier: str = "lite") -> None:
    """워커 테스트용: 가짜 총괄 에이전트를 만드는 `build(**kwargs)` 를 워커의 구조화 호출 자리
    (`menu_agent._invoke_structured_model`)에 끼우고, 경로를 올릴 수 없는 `tier` 로 고정한다.

    Phase 268 전에는 이런 테스트가 `build_menu_supervisor` 를 바꾸고 `deep` 등급을 고정했다 —
    그 등급과 총괄 에이전트는 지웠다."""
    from app.services import menu_graph

    llm = _CallbackLlm()

    def fake_structured(
        _model_name: str, system: str, user: str, *, on_message: Any = None, **_limits: Any
    ) -> MenuRecommendationAgentOutput:
        llm.on_message = on_message
        supervisor = build(llm=llm, fridge_only="냉장고 재료 전용 모드" in system)
        result = supervisor.invoke({"messages": [{"role": "user", "content": user}]}, config=None)
        return parse_supervisor_result(result)

    monkeypatch.setattr(menu_agent, "_invoke_structured_model", fake_structured)
    monkeypatch.setattr(
        menu_graph,
        "decide_route",
        lambda *_a, **_k: menu_graph.Route(tier, "테스트 고정", allowed=(tier,)),
    )
