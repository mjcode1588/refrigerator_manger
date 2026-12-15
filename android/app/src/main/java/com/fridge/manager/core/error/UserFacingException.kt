package com.fridge.manager.core.error

/**
 * Phase 89: 메시지를 사용자에게 그대로 보여 줘도 되는(앱이 한국어 문구로 만든) 예외 표시.
 *
 * [com.fridge.manager.core.network.NetworkErrorMessages.userMessage] 는 HTTP·연결 오류가 아닌 예외 중
 * 이 표시가 있는 것만 원문을 보여 주고, 나머지(라이브러리·시스템 예외의 영어 원문)는 기본 문구로 바꾼다.
 */
interface UserFacingException
