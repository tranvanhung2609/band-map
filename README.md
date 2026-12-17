# BandMap

Dẫn đường rẽ-theo-rẽ lên **Xiaomi Smart Band 10** từ điện thoại Android, dự án cá nhân, phi thương mại.

- **Dẫn đường trong app**: chọn điểm đến trên bản đồ (MapLibre, tile VersaTiles), tuyến OSRM, màn dẫn đường trên điện thoại, chỉ dẫn + bản đồ gửi lên band.
- **Theo Google Maps**: đọc thông báo dẫn đường của Google Maps (quyền Truy cập thông báo) và chuyển lên band.
- **Trên band**: quick app Vela (`rpk/`) hai chế độ: chữ (mũi tên, khoảng cách, chỉ dẫn, biển giới hạn tốc độ, tốc độ, giờ đến, bước kế) và bản đồ (ảnh 212×520 có tuyến, panel chỉ dẫn mờ).
- **Kênh tới band**: qua Mi Fitness (XMS, mỗi tin ≤ 4096 byte) khi dẫn đường; nối Bluetooth trực tiếp (giao thức Mi Wear) chỉ để cài/gỡ app trên band.

## Cấu trúc

| Thư mục | Nội dung |
|---|---|
| `android/` | App Android (Kotlin, minSdk 26, targetSdk 35) |
| `rpk/` | Quick app cho band (aiot-toolkit), bản đóng gói nằm ở `android/app/src/main/assets/bandmap.rpk` |
| `data/` | Script tạo style bản đồ tối (`make_style.py`) và dữ liệu giới hạn tốc độ Hà Nội (`fetch_hanoi.py`) |
| `.github/workflows/release.yml` | Build APK khi đẩy tag `v*` và đính vào GitHub Release |

## Build

```bash
# App band (cần Node 18+; sinh rpk/dist/*.rpk, gradle tự chép vào assets)
cd rpk && npm install && npm run release

# APK debug
cd android && ./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Ký RPK release cần `rpk/sign/release/private.pem` + `certificate.pem` (không nằm trong kho), **xuất từ chính keystore ký APK**: hai bên khác chứng chỉ thì Mi Fitness trả `SIGNATURE_VERIFY_FAILED` và band không nhận gì. Đổi khoá thì phải cài lại app trên band (cài đè được, không cần gỡ).

## Phát hành

Đẩy tag dạng `vX.Y.Z`:

```bash
git tag v0.1.0 && git push origin v0.1.0
```

GitHub Actions build `BandMap-X.Y.Z.apk`, tạo Release kèm APK và `bandmap.rpk`. Để ký bằng khoá riêng, đặt secrets `KEYSTORE_B64` (keystore mã hoá base64), `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`; không có thì APK ký bằng khoá debug của CI.

## Cập nhật từ trong app

App tự kiểm tra bản mới mỗi khi mở và hiện popup "Có bản X"; không mở app thì kiểm tra nền khoảng 6 giờ một lần và báo bằng thông báo. Bấm Cập nhật là tải với vòng tròn tiến độ, xác nhận cài, cài xong app tự mở lại. Nếu gói app cho band kèm theo mới hơn bản trên band, app gợi ý cập nhật band ngay sau đó.

Cài đặt → **Cập nhật ứng dụng**: app hỏi bản phát hành mới nhất trên GitHub, tải APK về rồi gọi trình cài của hệ thống (lần đầu Android hỏi cho phép BandMap cài ứng dụng). Kho riêng tư thì bấm "Token GitHub" trong bảng đó và dán fine-grained token chỉ có quyền đọc Contents.

APK trên GitHub phải cùng chữ ký với bản đang cài thì mới cập nhật đè được: keystore dùng để ký phải là cùng một tệp ở mọi lần build (đưa lên secrets của kho, không bao giờ đưa vào git). Đổi khoá ký thì phải gỡ app một lần rồi cài lại bản mới.

## Cài đặt và quyền

1. Cài APK, mở BandMap, cấp quyền vị trí, Bluetooth, thông báo.
2. HyperOS/MIUI: bật **Tự khởi chạy** cho BandMap (nếu không, hệ thống không gắn dịch vụ đọc thông báo Google Maps) và tắt tối ưu pin.
3. Tab Kết nối: nhập thông tin band từ nhật ký Mi Fitness (hướng dẫn trong app), rồi cài app lên band.
4. Google Maps: cấp **Truy cập thông báo**, bật "Tự chuyển lên band".

## Ghi chú bảo mật

Nhật ký Mi Fitness chứa khoá ghép đôi band. Không commit nhật ký, keystore, `*.pem`; `.gitignore` đã loại các tệp này. Thông tin band lưu trong EncryptedSharedPreferences trên máy.

## Giấy phép

Dự án cá nhân, không liên kết với Xiaomi hay Google. Dùng cho mục đích học tập.
