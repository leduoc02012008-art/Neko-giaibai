AI Study Overlay — Build APK bằng điện thoại qua GitHub Actions
==============================================================

Không cần máy tính, làm theo 5 bước ngay trên trình duyệt điện thoại:

1. Giải nén file zip này ra một thư mục trên điện thoại (dùng app Quản lý tệp / ZArchiver).
2. Đăng nhập GitHub (https://github.com) -> bấm dấu (+) góc trên -> New repository -> đặt tên bất kỳ (vd: ai-study-overlay) -> chọn Create repository.
3. Trong repo mới tạo, bấm "uploading an existing file" (bật chế độ Trang web cho máy tính nếu cần).
   - Lưu ý: GitHub web upload trực tiếp sẽ bỏ qua thư mục ẩn ".github", nên bạn có 2 cách:
     Cách A (khuyên dùng): Mở tab "Actions" trên GitHub -> chọn "set up a workflow yourself" -> dán toàn bộ nội dung file .github/workflows/build.yml vào -> bấm "Commit changes".
     Cách B: Upload các file/thư mục còn lại (app/, build.gradle.kts, settings.gradle.kts, gradle.properties) trước, rồi tạo workflow bằng Cách A.
4. Sang tab "Actions" -> chờ khoảng 3–5 phút cho bước "Build Debug APK" hiện dấu tích xanh.
5. Bấm vào lần chạy thành công -> kéo xuống mục "Artifacts" -> bấm tải "AIStudyOverlay-debug-apk" -> giải nén sẽ được file app-debug.apk để cài lên điện thoại.

Sau khi cài xong:
- Mở app "AI Study Overlay".
- Bấm bước 1 cấp quyền "Hiển thị trên ứng dụng khác".
- Bấm bước 2 "Bật bong bóng AI".
- Kéo thả bong bóng "AI" trên màn hình; chạm để mở Gemini / ChatGPT.
