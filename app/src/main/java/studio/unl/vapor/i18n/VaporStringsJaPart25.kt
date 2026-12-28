// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

/** 日本語詞典 · 分塊 25（カスタムプロバイダーのプロトコル選択とモデルの有効／無効スイッチ）。 */
internal fun vJaExact25(): Map<String, String> = mapOf(
    "自定义提供商" to "カスタムプロバイダー",
    "协议类型" to "プロトコルの種類",
    "Anthropic 协议" to "Anthropic プロトコル",
    "Gemini 协议" to "Gemini プロトコル",
    "Messages API · Claude 官方及兼容网关" to "Messages API · Claude 公式および互換ゲートウェイ",
    "generateContent API · Google Gemini 及兼容网关" to "generateContent API · Google Gemini および互換ゲートウェイ",
    "Chat Completions · 各类兼容网关与本地服务" to "Chat Completions · 各種互換ゲートウェイとローカルサービス",
    "启用模型" to "モデルを有効にする",
    "切换协议只改变请求格式与默认地址，已填写的 API Key 与模型列表会保留。" to "プロトコルを切り替えてもリクエスト形式と既定の URL が変わるだけで、入力済みの API キーとモデル一覧は保持されます。",
    "换个关键词，或清除搜索后选择「自定义提供商」" to "別のキーワードを試すか、検索をクリアして「カスタムプロバイダー」を選択してください",
    // デフォルトペルソナのカスタマイズとリセット
    "已自定义" to "カスタム済み",
    "恢复默认人格" to "デフォルトのペルソナに戻す",
    "编辑默认人格" to "デフォルトのペルソナを編集",
    "已恢复默认人格" to "デフォルトのペルソナに戻しました",
    "恢复默认人格？" to "デフォルトのペルソナに戻しますか？",
    "默认人格的自定义设定会被清除，回到出厂的「不附加额外设定，保持 Vapor 默认风格」。" to "デフォルトのペルソナのカスタム設定は消去され、出荷時の「追加の設定を加えず、Vaporのデフォルトスタイルを維持する」に戻ります。",
)

internal fun vJaPattern25(): List<Pair<String, String>> = listOf(
    "停用 {}" to "{} を無効にする",
    "启用 {}" to "{} を有効にする",
)