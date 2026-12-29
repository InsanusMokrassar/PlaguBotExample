# Changelog

## 0.8.0

- Move bans, captcha and welcome into the bot. In existing configurations, change the package prefix
  for these three plugins from `dev.inmo.plagubot.plugins` to `dev.inmo.plagubot.example.plugins`
  as shown in [config.json](./config.json). Existing database settings remain compatible.

## 0.7.0

- Update Kotlin plugins and standard library: `2.4.21` -> `2.5.0`.
- Update Kotlin Serialization CBOR: `1.11.0` -> `1.13.0`.
- Update MicroUtils: `0.32.0` -> `0.33.2`.
- Update TelegramBotAPI: `37.1.0` -> `38.1.0`.
- Update PlaguBot: `14.0.0` -> `15.0.0`.
- Update PlaguBotPlugins: `0.29.0` -> `0.30.0`.
- Publish the Docker `latest` tag only from `master`.

## 0.6.0

- Update Kotlin plugins and standard library: `2.3.21` -> `2.4.21`.
- Update Gradle: `8.12.1` -> `9.7.0`; migrate application and Kotlin compiler DSL settings.
- Update PlaguBot: `12.0.0` -> `14.0.0`.
- Update PlaguBotPlugins: `0.27.0` -> `0.29.0`.
- Update MicroUtils: `0.30.0` -> `0.32.0`.
- Update TelegramBotAPI: `35.1.0` -> `37.1.0`.
- Use JDK 17 for CI builds and supported Liberica JDK `21.0.12.1` for Docker runtime; preserve JVM target 17.
