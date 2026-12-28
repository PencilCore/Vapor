// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

/** 韓国語詞典 · 分塊 25(사용자 지정 공급자의 프로토콜 선택과 모델 사용/중지 스위치). */
internal fun vKoExact25(): Map<String, String> = mapOf(
    "自定义提供商" to "사용자 지정 공급자",
    "协议类型" to "프로토콜 유형",
    "Anthropic 协议" to "Anthropic 프로토콜",
    "Gemini 协议" to "Gemini 프로토콜",
    "Messages API · Claude 官方及兼容网关" to "Messages API · Claude 공식 및 호환 게이트웨이",
    "generateContent API · Google Gemini 及兼容网关" to "generateContent API · Google Gemini 및 호환 게이트웨이",
    "Chat Completions · 各类兼容网关与本地服务" to "Chat Completions · 각종 호환 게이트웨이 및 로컬 서비스",
    "启用模型" to "모델 사용",
    "切换协议只改变请求格式与默认地址，已填写的 API Key 与模型列表会保留。" to "프로토콜을 전환해도 요청 형식과 기본 주소만 바뀌며, 입력한 API Key와 모델 목록은 유지됩니다.",
    "换个关键词，或清除搜索后选择「自定义提供商」" to "다른 키워드를 검색하거나 검색을 지운 뒤 「사용자 지정 공급자」를 선택하세요",
    // 기본 페르소나 사용자 지정 및 복원
    "已自定义" to "사용자 지정됨",
    "恢复默认人格" to "기본 페르소나 복원",
    "编辑默认人格" to "기본 페르소나 편집",
    "已恢复默认人格" to "기본 페르소나를 복원했습니다",
    "恢复默认人格？" to "기본 페르소나를 복원할까요?",
    "默认人格的自定义设定会被清除，回到出厂的「不附加额外设定，保持 Vapor 默认风格」。" to "기본 페르소나의 사용자 지정 설정이 지워지고, 출고 시의 「추가 설정 없이 Vapor 기본 스타일 유지」 상태로 돌아갑니다.",
)

internal fun vKoPattern25(): List<Pair<String, String>> = listOf(
    "停用 {}" to "{} 사용 중지",
    "启用 {}" to "{} 사용",
)