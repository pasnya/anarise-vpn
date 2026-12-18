package io.github.pasnya.anarise

import androidx.compose.runtime.mutableStateOf

internal val english = mutableStateOf(false)

internal fun tr(ru: String, en: String) = if (english.value) en else ru

internal fun probeHint(status: String) = when (status) {
    "Ошибка конфигурации" -> tr("Ссылка повреждена. Импортируйте её заново.", "Invalid link. Import it again.")
    "Не установлен VPN-модуль" -> tr("Не хватает файлов VPN. Переустановите приложение.", "VPN files are missing. Reinstall the app.")
    "Ошибка запуска VPN-модуля" -> tr("Не удалось запустить VPN. Закройте другие VPN и повторите попытку.", "Could not start the VPN. Close other VPN apps and retry.")
    "Проверка недоступна при активном VPN" -> tr("Отключите VPN и повторите проверку.", "Disconnect the VPN and retry.")
    "Таймаут проверки" -> tr("Сервер не ответил вовремя. Повторите проверку или смените сервер.", "The server took too long to respond. Retry or switch servers.")
    "Трафик не подтверждён" -> tr("Проверьте интернет и повторите проверку.", "Check your internet and retry.")
    "Неверный ответ тестового сайта" -> tr("Проверочный сайт недоступен. Попробуйте позже.", "Test site unavailable. Try again later.")
    "Трафик подтверждён" -> tr("Трафик подтверждён", "Traffic verified")
    "Частичная доступность" -> tr("Частичная доступность", "Limited connectivity")
    "Проверка устарела" -> tr("Проверка устарела", "Check expired")
    "Не проверен" -> tr("Не проверен", "Not checked")
    else -> status
}
