# Wordway

> Ứng dụng học từ vựng theo ngữ cảnh dành cho người Việt — chụp ảnh, nói hoặc nhập chữ để học từ mới bằng AI ngoại tuyến (Gemma 4 trên thiết bị) hoặc AI đám mây, ôn tập theo thuật toán lặp lại ngắt quãng FSRS-5, luyện mini-game và chia sẻ khoảnh khắc học tập cùng nhóm bạn.

[![Wordway CI](https://github.com/phantatdung233/Wordway/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/phantatdung233/Wordway/actions/workflows/ci.yml)
[![Wordway Android APK](https://img.shields.io/github/v/release/phantatdung233/Wordway?label=Android%20APK)](https://github.com/phantatdung233/Wordway/releases/latest)

---

## Tính năng chính

- **Hỏi từ bằng Chụp · Nói · Nhập**: Nhận diện vật thể và giải thích song ngữ trực tiếp trên điện thoại (**Gemma 4** qua LiteRT-LM, **Supertonic 3 TTS** & **Zipformer/Whisper ASR** qua ONNX Runtime) hoặc qua **AI đám mây** (stateless, không lưu ảnh/âm thanh).
- **Bộ thẻ trực quan & Ôn tập FSRS-5**: Tự động tạo thẻ song ngữ kèm phiên âm, nghĩa, ví dụ, phát âm AI và tách nền vật thể thành sticker; ôn tập thông minh theo lịch FSRS-5.
- **Đa ngôn ngữ đích**: Hỗ trợ nhiều ngôn ngữ học với thang trình độ chuẩn riêng và phong cách gia sư tùy chọn.
- **Tiến độ 7 ngày, Chuỗi & Mini-game**: Theo dõi chuỗi ngày học, thống kê 7 ngày gần nhất và luyện trí nhớ qua các mini-game tương tác.
- **Moments & Nhóm bạn (tùy chọn)**: Đăng nhập Email OTP / Google, kết bạn nhóm riêng tư tối đa 20 người và chia sẻ khoảnh khắc học từ vựng bằng ảnh vuông đã xóa EXIF.

---

## Cài nhanh trên Android (không cần build)

Tải file APK mới nhất tại trang [GitHub Releases](https://github.com/phantatdung233/Wordway/releases/latest) và cài trực tiếp lên điện thoại Android (Android 8.0+ / API 26+):

- **`Wordway-v1.0.1-arm64.apk`** *(khuyên dùng)* — gọn nhẹ cho hầu hết điện thoại Android hiện đại (`arm64-v8a`).
- **`Wordway-v1.0.1-universal.apk`** — tương thích mọi kiến trúc CPU (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`).
- Kèm **`SHA256SUMS.txt`** để đối chiếu toàn vẹn file sau khi tải.

---

## Yêu cầu môi trường (cho lập trình viên)

| Công cụ | Phiên bản | Dùng cho |
| :--- | :--- | :--- |
| **JDK** | 21 | Build KMP `shared` và Android (`mobile/`) |
| **Android SDK** | `compileSdk 36` (`ANDROID_HOME`) | Build/cài ứng dụng Android |
| **Node.js & pnpm** | Node `>= 22`, pnpm `12.14.0` | Backend TypeScript (`server/`) |
| **Python** | `>= 3.11` | Inference worker (`inference/`) và scripts kiểm tra |
| **Docker** | Docker Engine + Compose v2 | Chạy toàn bộ backend stack (`compose.yaml`) |
| **Xcode** *(tùy chọn, macOS)* | Xcode 16+ | Chạy ứng dụng iOS (`mobile/iosApp`) |

---

## Cách chạy dự án

### Bước 1: Clone repo và tạo file `.env`

```bash
git clone https://github.com/phantatdung233/Wordway.git
cd Wordway
cp .env.example .env
```

Mở `.env` và điền các biến cần dùng nếu muốn bật **AI đám mây** và **Moments** (chế độ **AI ngoại tuyến** không cần cấu hình backend):
- `WORDWAY_GEMINI_API_KEY`: API key cho AI đám mây (`WORDWAY_INFERENCE_BACKEND=gemini`).
- `WORDWAY_GOOGLE_WEB_CLIENT_ID`: Google OAuth Client ID cho đăng nhập Google.
- `WORDWAY_SMTP_*`: cấu hình SMTP (ví dụ Gmail App Password) cho Email OTP.
- `WORDWAY_CLOUD_BASE_URL`, `WORDWAY_MOMENTS_BASE_URL`, `WORDWAY_PUBLIC_BASE_URL`: địa chỉ public của Cloud API, Moments API và MinIO/S3.

### Bước 2: Khởi chạy Backend

**Cách 1 — Chạy bằng Docker Compose (khuyên dùng):**

```bash
docker compose up -d --build
docker compose ps
```

Các dịch vụ mặc định:
- **Cloud API**: `http://127.0.0.1:8081/healthz`
- **Moments API**: `http://127.0.0.1:8082/healthz`
- **Admin & Moderation Web**: `http://127.0.0.1:8083/healthz`
- **MinIO Storage**: `http://127.0.0.1:9000` (Console: `http://127.0.0.1:9001`)

**Cách 2 — Chạy nhanh local không cần Docker (dev mode):**

```bash
pnpm dev:stack
```

### Bước 3: Build và cài ứng dụng Android

```bash
# Nạp cấu hình từ .env rồi build APK (bản universal hoặc gọn cho arm64)
set -a && source .env && set +a
(cd mobile && ./gradlew :androidApp:assembleDebug)
# Hoặc chỉ build cho điện thoại 64-bit (arm64-v8a):
(cd mobile && ./gradlew :androidApp:assembleDebug -PWORDWAY_ABI_FILTERS=arm64-v8a)

# Cài lên điện thoại Android đang cắm cáp USB (adb)
adb install -r mobile/androidApp/build/outputs/apk/debug/wordway-v1.0.1-debug.apk
```

File APK đầu ra nằm tại `mobile/androidApp/build/outputs/apk/debug/wordway-v1.0.1-debug.apk` (hoặc `wordway-v1.0.1-arm64-debug.apk` khi lọc ABI).

---

## Kiểm tra & Test

Chạy toàn bộ bộ kiểm tra (Mobile, Server, Inference, Guardrails):

```bash
./scripts/check.sh
```

Hoặc chạy riêng từng phần:

```bash
# KMP shared + Android lint & unit tests
(cd mobile && ./gradlew :shared:ktlintCheck :androidApp:ktlintCheck :shared:jvmTest :androidApp:testDebugUnitTest)

# TypeScript server lint, typecheck & Vitest
pnpm --dir server run check

# Python inference format, lint, typecheck & pytest
(cd inference && .venv/bin/ruff format --check src tests && .venv/bin/ruff check src tests && .venv/bin/mypy src && .venv/bin/pytest)

# Domain guardrails
inference/.venv/bin/python scripts/check-domain-guardrails.py
```

---

## Cấu trúc thư mục

```text
.
├── mobile/
│   ├── shared/           # KMP core: SQLDelight, FSRS-5, WordwayCore 5 module (ADR-0008), AI & Speech engines
│   ├── androidApp/       # Ứng dụng Android (Jetpack Compose, CameraX, ML Kit, LiteRT-LM, ONNX Runtime)
│   └── iosApp/           # Ứng dụng iOS (SwiftUI iOS 17+, WidgetKit)
├── server/packages/      # Backend Node.js/TypeScript: cloud, moments, admin-web, contracts, @wordway/server-auth
├── inference/            # Worker Python FastAPI (stateless) xử lý AI đám mây
├── contracts/            # JSON Schemas & OpenAPI 3.1 dùng chung giữa Mobile / Server / Inference
├── infra/docker/         # Dockerfile non-root cho server và inference worker
├── scripts/              # Scripts kiểm tra CI, dev-stack và domain guardrails
├── docs/                 # ADR, UI kit, benchmark thiết bị (docs/benchmarks/m0-device-benchmark.md), tài liệu release
└── compose.yaml          # Docker Compose đầy đủ cho toàn bộ backend
```

---

## Tài liệu liên quan

- **Đặc tả sản phẩm**: [`PRD-WordWay.md`](./PRD-WordWay.md)
- **Từ điển miền (Domain Glossary)**: [`GLOSSARY.md`](./GLOSSARY.md)
- **Hệ thống thiết kế UI**: [`docs/design/wordway-ui-kit.md`](./docs/design/wordway-ui-kit.md)
- **Quyết định kiến trúc (ADRs)**: [`docs/adr/`](./docs/adr/)
- **Benchmark thiết bị thực tế**: [`docs/benchmarks/m0-device-benchmark.md`](./docs/benchmarks/m0-device-benchmark.md)
- **Giấy phép mã nguồn mở & bên thứ ba**: [`docs/release/third-party-licenses.md`](./docs/release/third-party-licenses.md)
