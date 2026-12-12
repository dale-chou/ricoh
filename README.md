# GR II 匯入（非官方測試版 0.1）

尚未編譯，也未在實機或 GR II 上測試。需要 Android 10 以上。

## 用 GitHub 產生 APK
1. （已建立）
2. （已上傳）
3. 確認有 `.github/workflows/build.yml`。網頁拖曳上傳常會漏掉 `.` 開頭的資料夾；
   漏掉時用 Add file > Create new file，檔名輸入 `.github/workflows/build.yml`，貼上內容。
4. 到 Actions 分頁，選 Build APK > Run workflow。
5. 成功後在該次執行頁面下方下載 `gr2import-apk`，解壓縮得到 `app-debug.apk`。
6. 傳到手機開啟，依提示允許安裝未知來源的應用程式。

每次重新打包的簽章可能不同，更新前需先移除舊版（已匯入紀錄會清除）。
