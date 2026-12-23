# 原檔傳 OrigShare

把 Android 手機裡的照片**原檔（含拍攝位置 GPS）**傳給同一個 Wi-Fi／熱點裡的其他手機。接收端只要有瀏覽器，不必安裝任何 App。

## 為什麼要做這個

Android 10 以後，App 沒有 `ACCESS_MEDIA_LOCATION` 權限時，系統會在讀取照片的那一刻刪掉 GPS 資訊。LocalSend、檔案管理器、瀏覽器上傳都會中招（已實測：LocalSend「檔案」模式傳出的照片沒有位置）。

本 App：

1. 申請 `ACCESS_MEDIA_LOCATION`
2. 讀照片時一律走 `MediaStore.setRequireOriginal()`，取得未被修改的原檔
3. 在區網開一個小型 HTTP 伺服器，接收端用瀏覽器挑照片下載

## 使用方式

**傳送端**（例如陸版紅米）

1. 安裝 APK（從本 repo 的 Releases 下載）
2. 打開 App，允許「照片」和「照片位置」兩項權限
3. 畫面會顯示網址，例如 `http://192.168.1.23:8080/?k=ab3k9x`

**接收端**（任何手機）

1. 連上同一個 Wi-Fi，或連上傳送端開的熱點
2. 用瀏覽器打開上面的網址
3. 點選照片 →「逐張下載」或「打包 ZIP」
4. 照片左下角 📍 表示原檔有位置，⚠ 表示這張本來就沒有位置

## 安全

- 網址中的 `k=` 是每次開 App 隨機產生的通行碼，沒有它無法存取
- 只在 App 畫面開著時運作；關掉 App 伺服器即停止
- 簽章金鑰 `app/origshare.keystore` 刻意放在 repo 內，只為了讓新版能直接覆蓋安裝，**不是機密**，也不適合用於上架

## 編譯

推送到 `main` 後，GitHub Actions 會自動編譯並發佈 Release（附 APK 直接下載連結）。

## 變更紀錄

### v1.0.0（2026-12-23）

- 首版
- 以 `setRequireOriginal` + `ACCESS_MEDIA_LOCATION` 讀取原檔，保留 GPS EXIF
- 區網 HTTP 伺服器 + 通行碼
- 接收端網頁：縮圖瀏覽、多選、逐張下載、ZIP 打包、每張照片的位置檢查（📍／⚠）
- 支援 Android 10 以上；Android 14 部分照片授權模式可用
- 目前僅支援照片，不含影片
