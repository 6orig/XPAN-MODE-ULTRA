<div align="center">

# 📷 Hassle Kam.

**Ứng dụng chụp ảnh Android mô phỏng máy ảnh Hasselblad: khổ panorama XPAN 65:24 và giao diện X2D II 4:3**

[![Tải APK](https://img.shields.io/badge/T%E1%BA%A3i_APK-b%E1%BA%A3n_m%E1%BB%9Bi_nh%E1%BA%A5t-F47B20?style=for-the-badge&logo=android&logoColor=white)](../../releases/latest)

<!--
  Muốn hiện số phiên bản + lượt tải: bỏ comment 2 dòng dưới và đổi USER/REPO thành tên tài khoản / tên repo của bạn.
  ![Release](https://img.shields.io/github/v/release/USER/REPO?style=flat-square&color=F47B20)
  ![Downloads](https://img.shields.io/github/downloads/USER/REPO/total?style=flat-square&color=F47B20)
-->
![Android](https://img.shields.io/badge/Android-10%2B-3DDC84?style=flat-square&logo=android&logoColor=white)
![Camera2](https://img.shields.io/badge/Camera2-RAW%20%7C%20HQ%20%7C%20Night-444?style=flat-square)

</div>

---

## ⬇️ Tải về

1. Vào trang **[Releases](../../releases/latest)** (hoặc bấm nút **Tải APK** ở trên).
2. Ở mục **Assets** của bản mới nhất, tải file có đuôi **`.apk`** (ví dụ `Hassle-Kam-v5.1.apk`).
3. Mở file vừa tải trên điện thoại và làm theo phần **Cài đặt** bên dưới.

> 💡 Chưa thấy mục Releases? Chủ repo cần tạo bản phát hành đầu tiên (xem phần *Dành cho người phát triển*).

## 📲 Cài đặt

1. Mở file `.apk` đã tải. Nếu máy hỏi, bấm **Cài đặt** → bật **Cho phép từ nguồn này** cho trình duyệt / trình quản lý tệp bạn đang dùng → quay lại bấm **Cài đặt**.
2. Nếu Google Play Protect cảnh báo "ứng dụng không xác định", chọn **Vẫn cài đặt** (app này không đăng trên Google Play).
3. Mở app, bấm **Cho phép** quyền **Máy ảnh** khi được hỏi.
4. Ảnh chụp được lưu trong thư mục **`Pictures/Xpan-Mode`** (xem trong Thư viện / Google Photos).

**Cập nhật bản mới:** chỉ cần tải APK mới và cài đè lên. Mọi bản đều ký cùng một chữ ký nên **không mất cài đặt cũ**.

## ✅ Yêu cầu

| | |
|---|---|
| Hệ điều hành | Android **10** (API 29) trở lên |
| Camera | Máy hỗ trợ **Camera2** (hầu hết máy từ 2019 trở đi) |
| Khuyến nghị | Máy có nhiều camera (góc rộng / chính / tele) để dùng đủ các nút tiêu cự |

> Một số hãng chặn app bên thứ ba mở camera vật lý phụ. Khi đó app tự dùng camera logic thay thế, nên số nút tiêu cự có thể ít hơn.

## ✨ Tính năng

**🎞️ Hai thân máy**
- **XPAN 65:24** – khổ panorama ngang, giao diện kiểu máy phim, nhãn HASSELBLAD.
- **X2D II 4:3** – giao diện mô phỏng Hasselblad X2D II: màn hình 4:3, 4 phím bên phải màn hình, bánh xe EV / lấy nét, nút chụp cam, tay cầm bọc da.
- Chuyển nhanh ở menu **XPAN ›** / **X2D II ›**.

**📸 Chất lượng ảnh**
- **HQ** – chụp nhiều khung rồi ghép, giữ chi tiết cao, giảm nhiễu.
- **UP (Ultra Pixel)** – ảnh độ phân giải siêu cao.
- **Live Art** – ảnh động (Live Photo) nhúng ngay trong file JPEG.
- **Thiếu sáng (LUNA Night)** và **phơi sáng lâu**, **vệt sáng** cho cảnh tối.
- Tuỳ chọn lưu **RAW (DNG)** ở máy hỗ trợ.

**🎨 Màu sắc**
- Bộ lọc: Original, Natural, Portrait, Landscape, XPan Chrome, Golden Hour, Mono, Fuji Film, Leica M9, Vivo Zeiss… và **bộ lọc tự lưu**.
- **Bảng màu** hai chiều (Tone × Color) và thanh cường độ.

**🎛️ Điều khiển**
- Chỉnh tay: EV, tốc độ màn trập, ISO, cân bằng trắng, lấy nét.
- Chạm để lấy nét / đo sáng, chụm hai ngón để zoom, hẹn giờ kiểu cần gạt.
- Hiệu ứng chụp: **Rửa film** hoặc **Màn chập**; ảnh có khung / không khung.

## 🖼️ Ảnh chụp màn hình

<!-- Thay bằng ảnh thật: tạo thư mục docs/screenshots, chép ảnh vào rồi sửa đường dẫn -->
| XPAN 65:24 | X2D II 4:3 | Bảng màu |
|:---:|:---:|:---:|
| <img src="docs/screenshots/xpan.jpg" width="260"> | <img src="docs/screenshots/x2d.jpg" width="260"> | <img src="docs/screenshots/palette.jpg" width="260"> |

## ❓ Câu hỏi thường gặp

<details>
<summary><b>Không cài được app / báo "App not installed"</b></summary>

- Máy cần Android 10 trở lên.
- Nếu trước đây bạn cài một bản **ký bằng chữ ký khác** (bản thử cũ), hãy **gỡ bản cũ** rồi cài lại.
- Kiểm tra còn đủ dung lượng trống.
</details>

<details>
<summary><b>Ảnh chụp ở đâu?</b></summary>

Trong thư mục `Pictures/Xpan-Mode`, mở bằng Thư viện của máy. Chạm vào ảnh thu nhỏ trong app để xem ảnh vừa chụp.
</details>

<details>
<summary><b>Live Art không hiện thành ảnh động trong Thư viện</b></summary>

Live Art lưu theo chuẩn Motion Photo của Google. Một số Thư viện của hãng khác chưa đọc chuẩn này. Hãy thử mở bằng **Google Photos**. Khi gửi qua Zalo / Messenger, ảnh bị nén và mất phần động, nên hãy gửi dưới dạng **tệp gốc**.
</details>

<details>
<summary><b>Ảnh bị nhiễu / vỡ khi phóng to</b></summary>

Bật **HQ** hoặc **UP** để chụp nhiều khung và ghép; với cảnh tối dùng **Thiếu sáng**. Thông tin máy và ảnh mẫu bạn gửi qua Issues sẽ giúp cải thiện thêm.
</details>

## 🐞 Báo lỗi & góp ý

Mở **[Issues](../../issues/new)** và ghi rõ:
- Tên máy + phiên bản Android (ví dụ *Xiaomi 14, HyperOS 2*)
- Phiên bản app (⚙ Cài đặt → cuối trang)
- Các bước làm xảy ra lỗi, kèm ảnh chụp màn hình nếu có

## 🛠️ Dành cho người phát triển

**Tự build**
- *GitHub Actions (không cần cài gì):* tab **Actions** → workflow **Build APK** → tải artifact `Xpan-Mode-debug-apk`.
- *Android Studio:* mở thư mục dự án, chờ Gradle sync rồi bấm **Run**. Cần **JDK 17**.

**Phát hành bản mới để mọi người tải được ở mục Releases**
1. Sửa `versionCode` / `versionName` trong `app/build.gradle.kts`.
2. Đẩy code lên, rồi tạo tag phiên bản, ví dụ:
   ```bash
   git tag v5.1
   git push origin v5.1
   ```
3. Workflow **Release APK** (`.github/workflows/release.yml`) tự build, ký và đính file `Hassle-Kam-v5.1.apk` vào một bản **Release** mới. Không cần làm gì thêm.

Ghi chú kỹ thuật chi tiết và lịch sử thay đổi: xem **[docs/DEV_NOTES.md](docs/DEV_NOTES.md)**.

## 📄 Giấy phép & lưu ý

- Dự án dùng cho **mục đích cá nhân / học tập**. <!-- Thêm file LICENSE nếu muốn cho phép người khác dùng lại mã nguồn, ví dụ MIT. -->
- Tên "Hasselblad", "X2D", "XPan" và phong cách thiết kế thuộc về chủ sở hữu thương hiệu tương ứng. Dự án này **không liên kết, không được tài trợ** bởi họ.
- App chỉ cần quyền **Máy ảnh**; ảnh được lưu trên máy của bạn, không gửi đi đâu.

<div align="center">

Nếu app hữu ích, hãy bấm ⭐ **Star** cho repo nhé!

</div>
