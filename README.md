<div align="center">

# 📷 Xpan-Mode

**Ứng dụng chụp ảnh Android mô phỏng máy ảnh Hasselblad — khung panorama XPan 65:24 và giao diện X2D II 4:3, kèm bộ xử lí ảnh nhiều khung LUNA.**

[![Release](https://img.shields.io/github/v/release/YOUR_USERNAME/XPAN-MODE?style=for-the-badge&color=F47B20&label=B%E1%BA%A3n%20m%E1%BB%9Bi%20nh%E1%BA%A5t)](https://github.com/YOUR_USERNAME/XPAN-MODE/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/YOUR_USERNAME/XPAN-MODE/total?style=for-the-badge&color=2B3835&label=L%C6%B0%E1%BB%A3t%20t%E1%BA%A3i)](https://github.com/YOUR_USERNAME/XPAN-MODE/releases)
![Android](https://img.shields.io/badge/Android-10%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white)

### [⬇️ TẢI APK MỚI NHẤT](https://github.com/YOUR_USERNAME/XPAN-MODE/releases/latest)

</div>

---

<!-- Thay bằng ảnh chụp màn hình thật: đặt ảnh vào thư mục docs/ rồi sửa đường dẫn bên dưới -->
<p align="center">
  <img src="docs/screenshot-x2d-dark.jpg" width="48%" alt="Giao diện X2D II – đen xám">
  <img src="docs/screenshot-x2d-green.jpg" width="48%" alt="Giao diện X2D II – xanh rêu">
</p>
<p align="center">
  <img src="docs/screenshot-xpan.jpg" width="48%" alt="Giao diện XPAN 65:24">
  <img src="docs/sample-photo.jpg" width="48%" alt="Ảnh mẫu">
</p>

## ⬇️ Cách tải và cài đặt (30 giây)

1. Mở trang **[Releases](https://github.com/YOUR_USERNAME/XPAN-MODE/releases/latest)** và tải tệp **`Xpan-Mode-*.apk`** ngay trên điện thoại.
2. Mở tệp vừa tải. Nếu máy hỏi, bật **"Cho phép cài đặt từ nguồn này"** cho trình duyệt hoặc trình quản lí tệp.
3. Bấm **Cài đặt** → mở **Xpan-Mode** → cho phép quyền **Camera**.
4. Xong! Ảnh được lưu trong thư mục `Pictures/Xpan-Mode`.

> **Cập nhật:** tải APK mới hơn rồi cài đè lên bản cũ. Mọi bản build đều dùng cùng một khoá ký nên **không mất cài đặt và bộ lọc riêng**.

**Yêu cầu:** Android 10 trở lên (API 29), máy có camera sau. Máy có nhiều ống kính (góc rộng, tele…) sẽ dùng được nhiều tiêu cự hơn.

## ✨ Tính năng

### Hai giao diện
| | **XPAN 65:24** | **X2D II 4:3** |
|---|---|---|
| Khổ ảnh | Panorama siêu rộng 65:24 | Khổ 4:3 đầy đủ của cảm biến |
| Giao diện | Thân máy Hasselblad / tối giản | Mô phỏng mặt lưng Hasselblad X2D II: màn hình 4:3, phím dọc, tay cầm bọc da, bánh xoay EV / MF |
| Màu thân máy | — | Đen xám hoặc **xanh rêu** (Cài đặt → X2D II) |

Chuyển giao diện: bấm nút **XPAN / X2D II** → *4:3 (X2D II)*. Mỗi ảnh nhớ khổ lúc chụp (tên tệp có hậu tố `_X2D` với ảnh 4:3).

### Chế độ chụp LUNA
- **LUNA. HQ** — ghép nhiều khung, căn chỉnh dưới điểm ảnh, giảm nhiễu, tăng chi tiết.
- **LUNA. HQ RAW** — ghép từ nhiều khung RAW (máy có hỗ trợ RAW).
- **LUNA. UP** — siêu phân giải đa khung, ảnh ra lớn hơn ảnh gốc nhờ chi tiết thật từ các khung lệch nhau.
- **LUNA. Night Art** — phơi sáng lâu và chụp thiếu sáng.
- **LUNA. Live Art** — ảnh kèm vài giây chuyển động.
- Chọn nhanh chế độ bằng nút dưới bánh xoay (X2D II) hoặc trong menu nút XPAN.

### Khác
- **Bộ lọc màu** (Original, Natural, Portrait, Landscape, XPan Chrome, Golden Hour, Mono…) với bảng chỉnh Tone × Color; tự tạo bộ lọc riêng.
- **Bánh xoay EV / MF**: vuốt để bù sáng hoặc lấy nét tay; nút chấm đỏ đổi nhanh EV ⇄ MF.
- **Thuỷ bình điện tử**: hai núm báo nghiêng trái/phải và ngẩng/cúi, chuyển trắng khi máy thẳng.
- Hẹn giờ, flash, lưới, khung ảnh có chữ khi xem lại, lưu RAW (DNG), chọn từng ống kính.
- Khoá hướng ngang cố định: nút chụp luôn nằm phía cổng sạc.

## ❓ Hỏi đáp nhanh

<details>
<summary><b>Máy báo "ứng dụng không an toàn / chặn cài đặt"?</b></summary>

APK tải ngoài CH Play nên Android hỏi xác nhận. Vào **Cài đặt → Ứng dụng → Truy cập đặc biệt → Cài ứng dụng không rõ** và cho phép trình duyệt bạn dùng để tải.
</details>

<details>
<summary><b>Chụp HQ / UP lâu hoặc báo "không thể ghép ảnh"?</b></summary>

Các chế độ này xử lí nhiều khung độ phân giải cao nên tốn RAM và thời gian, nhất là ở khổ 4:3. Hãy đóng bớt app nền, để máy khỏi nóng, giữ máy vững lúc chụp. Nếu vẫn lỗi, dùng HQ thay UP hoặc mở issue kèm tên máy.
</details>

<details>
<summary><b>Ảnh lưu ở đâu?</b></summary>

`Pictures/Xpan-Mode` trong thư viện ảnh của máy. Ảnh khổ 4:3 có hậu tố `_X2D` trong tên tệp.
</details>

<details>
<summary><b>Có tự cập nhật không?</b></summary>

Chưa. Bấm **Watch → Custom → Releases** trên GitHub để nhận thông báo khi có bản mới.
</details>

## 🛠️ Tự build

**Cách 1 — GitHub Actions (không cần cài gì):** fork repo → tab **Actions** → *Build APK* → **Run workflow** → tải artifact `Xpan-Mode-debug-apk`.

**Cách 2 — Android Studio:** mở thư mục dự án, đợi Gradle sync, bấm **Run**.

**Cách 3 — dòng lệnh:**
```bash
gradle assembleDebug        # cần JDK 17 và Android SDK 34
# APK: app/build/outputs/apk/debug/
```

### Phát hành bản mới (cho người bảo trì)
```bash
git tag v4.6.0
git push origin v4.6.0
```
Workflow `Release APK` tự build và đính APK vào trang **Releases** — người dùng chỉ cần bấm tải.

## 🧭 Cấu trúc mã nguồn

| Tệp | Vai trò |
|---|---|
| `MainActivity.kt` | Điều khiển chính, cài đặt, menu, chế độ chụp |
| `CameraController.kt` | Camera2: chọn ống kính, chụp nhiều khung, RAW |
| `MultiFrame.kt`, `LunaNight.kt`, `LiveArt.kt`, `RawHq.kt` | Bộ xử lí LUNA (ghép khung, thiếu sáng, ảnh động, RAW) |
| `PhotoProcessor.kt` | Cắt khung, ghép, bộ lọc, lưu ảnh |
| `Views.kt`, `X2d*.kt`, `PaletteViews.kt` | Giao diện XPAN và X2D II |

## 🤝 Đóng góp

Bug, ý tưởng, ảnh mẫu đều được hoan nghênh — mở **[Issue](https://github.com/YOUR_USERNAME/XPAN-MODE/issues)** (kèm tên máy, phiên bản Android, ảnh chụp màn hình) hoặc gửi Pull Request.

## ⚖️ Lưu ý

- Dự án cá nhân, **không liên kết với Hasselblad, OPPO hay bất kì hãng nào**. Tên "Hasselblad", "XPan", "X2D" thuộc về chủ sở hữu thương hiệu; dự án chỉ mô phỏng phong cách giao diện, dùng cho mục đích cá nhân / học tập.
- Ứng dụng chỉ dùng quyền **Camera** (và rung); không thu thập hay gửi dữ liệu nào ra ngoài máy.
- Giấy phép: *(chọn một, ví dụ MIT — thêm tệp `LICENSE`)*

---

<details>
<summary><b>🇬🇧 English summary</b></summary>

**Xpan-Mode** is an Android camera app that emulates Hasselblad's look and feel: a 65:24 XPan panorama mode and a 4:3 "X2D II" rear-screen UI, plus **LUNA** multi-frame processing (HQ, HQ RAW, UP super-resolution, Night Art, Live Art), custom colour filters, EV/MF dial and an electronic level.

**Install:** download the latest `Xpan-Mode-*.apk` from [Releases](https://github.com/YOUR_USERNAME/XPAN-MODE/releases/latest), allow installs from this source, open it and grant the Camera permission. Requires Android 10+.

Not affiliated with Hasselblad or OPPO. Trademarks belong to their owners.
</details>
