package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Launcher display language manager supporting all 8 selectable languages in Menu Home:
 * Indonesian (in), English (en), Malay (ms), Arabic (ar), Japanese (ja), Korean (ko),
 * Mandarin Chinese (zh-CN), and Vietnamese (vi).
 */
final class LauncherLocale {
    static final String KEY_OVERRIDE = "locale_override";
    static final String[][] CHOICES = {
            {"", "Auto (System)"},
            {"in", "Bahasa Indonesia"},
            {"en", "English"},
            {"ms", "Bahasa Melayu"},
            {"ar", "العربية (Arabic)"},
            {"ja", "日本語 (Japanese)"},
            {"ko", "한국어 (Korean)"},
            {"zh-CN", "中文 (Mandarin)"},
            {"vi", "Tiếng Việt"}
    };

    private static final Pattern TAG = Pattern.compile("[a-z]{2,3}(-[A-Za-z0-9]{1,8})*");

    // Columns per entry: {enKey, ms, ar, ja, ko, zh, vi}
    private static final String[][] PHRASES = {
            // Top bar & Control Center
            {"Control Center", "Pusat Kawalan", "مركز التحكم", "コントロールセンター", "제어 센터", "控制中心", "Trung tâm điều khiển"},
            {"CONTROL CENTER", "PUSAT KAWALAN", "مركز التحكم", "コントロールセンター", "제어 센터", "控制中心", "TRUNG TÂM ĐIỀU KHIỂN"},
            {"Google Search", "Carian Google", "بحث Google", "Google 検索", "Google 검색", "Google 搜索", "Tìm kiếm Google"},
            {"Gemini AI", "Pembantu AI Gemini", "مساعد Gemini الذكي", "Gemini AI", "Gemini AI", "Gemini AI 助手", "Trợ lý AI Gemini"},
            {"Recent Apps", "Aplikasi Terkini", "التطبيقات الأخيرة", "最近のアプリ", "최근 앱", "最近使用", "Ứng dụng gần đây"},
            {"Android Settings", "Tetapan Android", "إعدادات Android", "Android 設定", "Android 설정", "Android 设置", "Cài đặt Android"},
            {"Screensaver", "Penyelamat Skrin", "شاشة التوقف", "スクリーンセーバー", "화면 보호기", "屏幕保护", "Trình bảo vệ màn hình"},
            {"Storage", "Storan", "التخزين", "ストレージ", "저장공간", "存储空间", "Bộ nhớ"},
            {"Controls", "Kawalan", "عناصر التحكم", "コントロール", "제어", "控制", "Điều khiển"},
            {"Notifications", "Pemberitahuan", "الإشعارات", "通知", "알림", "通知", "Thông báo"},
            {"VPN ACTIVE", "VPN AKTIF", "VPN نشط", "VPN 接続中", "VPN 활성", "VPN 已连接", "VPN ĐANG BẬT"},
            {"Network", "Rangkaian", "الشبكة", "ネットワーク", "네트워크", "网络", "Mạng"},
            {"Accessories & Remote", "Aksesori & Alat Kawalan", "الملحقات وجهاز التحكم", "アクセサリとリモコン", "액세서리 및 리모컨", "配件与遥控器", "Phụ kiện & Điều khiển"},
            {"TV Storage", "Storan TV", "تخزين التلفاز", "TV ストレージ", "TV 저장공간", "电视存储", "Bộ nhớ TV"},
            {"Device storage", "Storan peranti", "تخزين الجهاز", "端末ストレージ", "기기 저장공간", "设备存储", "Bộ nhớ thiết bị"},
            {"RAM Boost", "Tingkat RAM", "تسريع الذاكرة", "メモリ最適化", "RAM 최적화", "内存加速", "Tăng tốc RAM"},
            {"1-Click clean", "Bersih 1-Klik", "تنظيف بنقرة واحدة", "ワンクリック掃除", "원클릭 정리", "一键清理", "Dọn 1 chạm"},
            {"Sports Hub", "Hab Sukan", "مركز الرياضة", "スポーツハブ", "스포츠 허브", "体育中心", "Trung tâm Thể thao"},
            {"Standings · Hold: Test Score", "Kedudukan · Tahan: Uji Skor", "الترتيب · مطولاً: اختبار", "順位表 · 長押し: テスト", "순위표 · 길게: 테스트", "积分榜 · 长按测试", "Bảng xếp hạng · Giữ: Thử"},
            {"Web Remote QR", "QR Alat Kawalan Web", "رمز التحكم عبر الويب", "Web リモコン QR", "웹 리모컨 QR", "网页遥控二维码", "QR Điều khiển Web"},
            {"TV Guide", "Panduan TV", "دليل التلفاز", "テレビ番組表", "TV 편성표", "电视节目表", "Lịch phát sóng TV"},
            {"Daily TV Guide", "Jadual TV Harian", "دليل البرامج اليومي", "本日の番組表", "오늘의 편성표", "每日节目表", "Lịch TV hằng ngày"},
            {"Prayer Times", "Waktu Solat", "مواقيت الصلاة", "礼拝時間", "기도 시간", "礼拜时间", "Giờ cầu nguyện"},
            {"Hold OK: Test Popup", "Tahan OK: Uji Pop Timbul", "اضغط مطولاً: اختبار", "OK長押し: テスト", "OK 길게: 테스트", "长按 OK 测试弹窗", "Giữ OK: Thử thông báo"},
            {"TV Reminders", "Peringatan TV", "تذكيرات التلفاز", "番組リマインダー", "TV 알림", "节目提醒", "Nhắc lịch TV"},
            {"Set schedule", "Tetapkan jadual", "ضبط الجدول", "スケジュール設定", "일정 설정", "设置日程", "Đặt lịch"},
            {"Popups & Slides", "Pop Timbul & Slaid", "النوافذ والشرائح", "ポップアップとスライド", "팝업 및 슬라이드", "弹窗与轮播", "Cửa sổ & Trình chiếu"},
            {"TV Channels", "Saluran TV", "قنوات التلفاز", "テレビチャンネル", "TV 채널", "电视频道", "Kênh TV"},
            {"Manage sources", "Urus sumber", "إدارة المصادر", "ソース管理", "소스 관리", "管理来源", "Quản lý nguồn"},
            {"Match Popups", "Pop Timbul Bola", "إشعارات المباريات", "試合ポップアップ", "경기 알림", "赛事弹窗", "Thông báo bóng đá"},
            {"League filter", "Penapis liga", "تصفية الدوريات", "リーグフィルター", "리그 필터", "联赛筛选", "Lọc giải đấu"},
            {"Sleep", "Tidur", "السكون", "スリープ", "취침 예약", "休眠", "Hẹn ngủ"},
            {"Screen", "Skrin", "الشاشة", "画面", "화면", "屏幕", "Màn hình"},
            {"Settings", "Tetapan", "الإعدادات", "設定", "설정", "设置", "Cài đặt"},
            {"Manage", "Urus", "إدارة", "管理", "관리", "管理", "Quản lý"},
            {"Close", "Tutup", "إغلاق", "閉じる", "닫기", "关闭", "Đóng"},
            {"Cancel", "Batal", "إلغاء", "キャンセル", "취소", "取消", "Hủy"},
            {"Save", "Simpan", "حفظ", "保存", "저장", "保存", "Lưu"},
            {"Save & Apply", "Simpan & Guna", "حفظ وتطبيق", "保存して適用", "저장 및 적용", "保存并应用", "Lưu & Áp dụng"},
            {"← Back", "← Kembali", "← رجوع", "← 戻る", "← 뒤로", "← 返回", "← Quay lại"},
            {"↻ Refresh", "↻ Muat Semula", "↻ تحديث", "↻ 更新", "↻ 새로고침", "↻ 刷新", "↻ Làm mới"},
            {"↻ Test Again", "↻ Uji Semula", "↻ إعادة الاختبار", "↻ 再テスト", "↻ 다시 테스트", "↻ 重新测试", "↻ Thử lại"},
            {"Today", "Hari Ini", "اليوم", "今日", "오늘", "今天", "Hôm nay"},
            {"‹ Month", "‹ Bulan", "‹ الشهر", "‹ 前月", "‹ 이전 달", "‹ 上月", "‹ Tháng trước"},
            {"Month ›", "Bulan ›", "الشهر ›", "次月 ›", "다음 달 ›", "下月 ›", "Tháng sau ›"},
            {"Location", "Lokasi", "الموقع", "場所", "위치", "位置", "Vị trí"},
            {"Weather Source", "Sumber Cuaca", "مصدر الطقس", "天気ソース", "날씨 소스", "天气来源", "Nguồn thời tiết"},
            {"Test Popup", "Uji Pop Timbul", "اختبار الإشعار", "ポップアップテスト", "팝업 테스트", "测试弹窗", "Thử thông báo"},
            {"Other App", "Aplikasi Lain", "تطبيق آخر", "他のアプリ", "다른 앱", "其他应用", "Ứng dụng khác"},
            {"Search", "Cari", "بحث", "検索", "검색", "搜索", "Tìm kiếm"},
            {"Voice", "Suara", "صوت", "音声", "음성", "语音", "Giọng nói"},
            {"Send", "Hantar", "إرسال", "送信", "보내기", "发送", "Gửi"},
            {"Translate", "Terjemahan", "ترجمة", "翻訳", "번역", "翻译", "Dịch"},
            {"Show Lyrics", "Lihat Lirik", "عرض الكلمات", "歌詞を表示", "가사 보기", "查看歌词", "Xem lời"},
            {"Music Video", "Video Muzik", "فيديو موسيقي", "ミュージックビデオ", "뮤직비디오", "音乐视频", "Video ca nhạc"},
            {"Source: Auto", "Sumber: Auto", "المصدر: تلقائي", "ソース: 自動", "소스: 자동", "来源: 自动", "Nguồn: Tự động"},
            {"Auto", "Auto", "تلقائي", "自動", "자동", "自动", "Tự động"},
            {"Off", "Mati", "إيقاف", "オフ", "꺼짐", "关闭", "Tắt"},
            {"ON", "AKTIF", "مفعّل", "オン", "켜짐", "开启", "BẬT"},
            {"OFF", "MATI", "متوقف", "オフ", "꺼짐", "关闭", "TẮT"},
            {"Off (Stay on Home)", "Mati (Kekal di Utama)", "إيقاف (البقاء في الرئيسية)", "オフ (ホームに留まる)", "꺼짐 (홈 유지)", "关闭 (停留在主屏)", "Tắt (Ở lại Trang chủ)"},
            {"All Apps", "Semua Aplikasi", "جميع التطبيقات", "すべてのアプリ", "모든 앱", "所有应用", "Tất cả ứng dụng"},

            // Home Menu & Themes
            {"TV Location (Auto / Manual)", "Lokasi TV (Auto / Manual)", "موقع التلفاز (تلقائي / يدوي)", "TV の場所 (自動 / 手動)", "TV 위치 (자동 / 수동)", "电视位置 (自动 / 手动)", "Vị trí TV (Tự động / Thủ công)"},
            {"Launcher Language", "Bahasa Pelancar", "لغة المشغّل", "ランチャー言語", "런처 언어", "启动器语言", "Ngôn ngữ Trình khởi chạy"},
            {"Start on Boot", "Mula Semasa Boot", "التشغيل عند البدء", "起動時に自動開始", "부팅 시 자동 실행", "开机自动启动", "Mở khi khởi động"},
            {"Dark Glass", "Kaca Gelap", "زجاج داكن", "ダークグラス", "다크 글래스", "深色玻璃", "Kính tối"},
            {"Light Glass", "Kaca Cerah", "زجاج فاتح", "ライトグラス", "라이트 글래스", "浅色玻璃", "Kính sáng"},
            {"Lite (Fast)", "Ringan (Pantas)", "خفيف (سريع)", "ライト (軽量)", "라이트 (가벼움)", "轻量模式 (流畅)", "Nhẹ (Nhanh)"},

            // Home Channels, Now Playing & Widgets
            {"Continue Watching", "Teruskan Menonton", "متابعة المشاهدة", "視聴を続ける", "이어서 시청", "继续观看", "Tiếp tục xem"},
            {"Recent Channels", "Saluran Terkini", "القنوات الأخيرة", "最近のチャンネル", "최근 채널", "最近频道", "Kênh gần đây"},
            {"Recommended", "Disyorkan", "مقترح لك", "おすすめ", "추천", "推荐内容", "Đề xuất"},
            {"LIVE TV", "TV LANGSUNG", "بث مباشر", "ライブ TV", "실시간 TV", "直播电视", "TV TRỰC TIẾP"},
            {"NOW PLAYING", "SEDANG DIMAINKAN", "قيد التشغيل", "再生中", "재생 중", "正在播放", "ĐANG PHÁT"},
            {"PAUSED", "DIJEDA", "متوقف مؤقتاً", "一時停止", "일시정지", "已暂停", "TẠM DỪNG"},
            {"PRAYER TIMES", "WAKTU SOLAT", "مواقيت الصلاة", "礼拝時間", "기도 시간", "礼拜时间", "GIỜ CẦU NGUYỆN"},
            {"DAILY QUOTE", "KUTIPAN HARI INI", "حكمة اليوم", "今日の名言", "오늘의 명언", "每日箴言", "TRÍCH DẪN HÔM NAY"},
            {"HADITH", "HADIS", "حديث", "ハディース", "하디스", "圣训", "HADITH"},
            {"COMPANION", "SAHABAT", "صحابي", "教友", "교우", "圣门弟子", "SAHABAT"},
            {"SCHOLAR", "ULAMA", "عالم", "学者", "학자", "学者", "HỌC GIẢ"},
            {"MOVIE CATALOG  ·  MULTI-SOURCE", "KATALOG FILEM  ·  PELBAGAI SUMBER", "دليل الأفلام · متعدد المصادر", "映画カタログ · マルチソース", "영화 카탈로그 · 멀티소스", "影视目录 · 多源聚合", "DANH MỤC PHIM · ĐA NGUỒN"},
            {"MOVIE CATALOG", "KATALOG FILEM", "دليل الأفلام", "映画カタログ", "영화 카탈로그", "影视目录", "DANH MỤC PHIM"},
            {"Loading Latest Catalog...", "Memuatkan Katalog Terkini...", "جارٍ تحميل أحدث الأفلام...", "最新カタログを読み込み中...", "최신 카탈로그 불러오는 중...", "正在加载最新片库...", "Đang tải danh mục mới nhất..."},
            {"Press OK to open", "Tekan OK untuk buka", "اضغط موافق للفتح", "OK で開く", "OK를 눌러 열기", "按确认键打开", "Nhấn OK để mở"},
            {"Press OK for synopsis & trailer", "Tekan OK untuk sinopsis & treler", "اضغط موافق للقصة والإعلان", "OK であらすじ・予告編", "OK로 줄거리 및 예고편 보기", "按确认键查看简介与预告", "Nhấn OK xem tóm tắt & trailer"},
            {"Movie", "Filem", "فيلم", "映画", "영화", "电影", "Phim"},
            {"MOVIE", "FILEM", "فيلم", "映画", "영화", "电影", "PHIM"},
            {"TV MONITOR  ·  PER APP", "PEMANTAU TV  ·  PER APLIKASI", "مراقب التلفاز · لكل تطبيق", "TV モニター · アプリ別", "TV 모니터 · 앱별", "电视监控 · 按应用", "GIÁM SÁT TV · THEO ỨNG DỤNG"},
            {"SCREEN TIME  ·  TODAY", "MASA SKRIN  ·  HARI INI", "وقت الشاشة · اليوم", "スクリーンタイム · 今日", "스크린 타임 · 오늘", "屏幕使用时间 · 今日", "THỜI GIAN DÙNG · HÔM NAY"},
            {"STORAGE  ·  PER APP", "STORAN  ·  PER APLIKASI", "التخزين · لكل تطبيق", "ストレージ · アプリ別", "저장공간 · 앱별", "存储空间 · 按应用", "BỘ NHỚ · THEO ỨNG DỤNG"},
            {"DATA USAGE  ·  TODAY", "KUOTA DATA  ·  HARI INI", "استهلاك البيانات · اليوم", "データ使用量 · 今日", "데이터 사용량 · 오늘", "流量使用 · 今日", "DỮ LIỆU · HÔM NAY"},
            {"DATA USAGE  ·  30 DAYS", "KUOTA DATA  ·  30 HARI", "استهلاك البيانات · 30 يوماً", "データ使用量 · 30日間", "데이터 사용량 · 30일", "流量使用 · 30天", "DỮ LIỆU · 30 NGÀY"},
            {"today", "hari ini", "اليوم", "今日", "오늘", "今日", "hôm nay"},
            {"30 days", "30 hari", "30 يوماً", "30日間", "30일", "30天", "30 ngày"},
            {"used", "digunakan", "مستخدم", "使用済み", "사용됨", "已用", "đã dùng"},
            {"Grant Access", "Beri Kebenaran", "منح الإذن", "権限を許可", "권한 허용", "授予权限", "Cấp quyền"},

            // Hub Screen Titles & Sections
            {"MOVIE & SERIES HUB", "HAB FILEM & SIRI", "مركز الأفلام والمسلسلات", "映画・ドラマハブ", "영화 및 시리즈 허브", "影视剧集中心", "KHO PHIM & SERIES"},
            {"Latest · All", "Terkini · Semua", "الأحدث · الكل", "最新 · すべて", "최신 · 전체", "最新 · 全部", "Mới nhất · Tất cả"},
            {"Trending Today", "Trending Hari Ini", "الرائج اليوم", "今日のトレンド", "오늘의 인기", "今日热门", "Thịnh hành hôm nay"},
            {"Now in Theaters", "Pawagam Terkini", "في السينما الآن", "劇場公開中", "현재 상영작", "正在热映", "Đang chiếu rạp"},
            {"IMDb Latest", "IMDb Terkini", "أحدث IMDb", "IMDb 最新", "IMDb 최신", "IMDb 最新", "IMDb Mới nhất"},
            {"TVMaze Live", "TVMaze Langsung", "TVMaze مباشر", "TVMaze 放送中", "TVMaze 방영", "TVMaze 今日播出", "TVMaze Trực tiếp"},
            {"Cast", "Pelakon", "طاقم التمثيل", "キャスト", "출연진", "演员阵容", "Diễn viên"},
            {"Synopsis", "Sinopsis", "القصة", "あらすじ", "줄거리", "剧情简介", "Tóm tắt"},
            {"\u25B6  Watch Trailer", "\u25B6  Tonton Treler", "\u25B6  مشاهدة الإعلان", "\u25B6  予告編を見る", "\u25B6  예고편 보기", "\u25B6  观看预告片", "\u25B6  Xem Trailer"},
            {"Watch in App", "Tonton di Aplikasi", "مشاهدة في التطبيق", "アプリで視聴", "앱에서 시청", "在应用中观看", "Xem trong ứng dụng"},
            {"SPORTS HUB · STANDINGS & SCORES", "HAB SUKAN · KEDUDUKAN & SKOR", "مركز الرياضة · الترتيب والنتائج", "スポーツハブ · 順位とスコア", "스포츠 허브 · 순위 및 스코어", "体育中心 · 积分与比分", "THỂ THAO · BẢNG XẾP HẠNG & TỈ SỐ"},
            {"STANDINGS", "KEDUDUKAN", "الترتيب", "順位表", "순위표", "积分榜", "BẢNG XẾP HẠNG"},
            {"LATEST SCORES & FIXTURES", "SKOR & JADUAL TERKINI", "أحدث النتائج والمباريات", "最新スコア・日程", "최신 스코어 및 일정", "最新比分与赛程", "TỈ SỐ & LỊCH THI ĐẤU"},
            {"Today's TV Guide", "Jadual TV Hari Ini", "دليل التلفاز اليوم", "今日の番組表", "오늘의 TV 편성표", "今日电视节目表", "Lịch TV hôm nay"},
            {"CHANNELS", "SENARAI SALURAN", "القنوات", "チャンネル一覧", "채널 목록", "频道列表", "DANH SÁCH KÊNH"},
            {"Select Channel", "Pilih Saluran", "اختر قناة", "チャンネルを選択", "채널 선택", "选择频道", "Chọn kênh"},
            {"CALENDAR HUB · GREGORIAN, HIJRI, HOLIDAYS & ISLAMIC DAYS", "HAB KALENDAR · MASIHI, HIJRAH & CUTI", "مركز التقويم · الميلادي والهجري", "カレンダーハブ · 西暦・ヒジュラ暦・祝日", "캘린더 허브 · 양력·히즈리·공휴일", "日历中心 · 公历、伊斯兰历与假日", "TRUNG TÂM LỊCH · DƯƠNG LỊCH & HỒI GIÁO"},
            {"HOLIDAYS & OBSERVANCES THIS MONTH", "CUTI & HARI PENTING BULAN INI", "العطلات والمناسبات هذا الشهر", "今月の祝日・記念日", "이번 달 공휴일 및 기념일", "本月节假日与纪念日", "NGÀY LỄ & SỰ KIỆN THÁNG NÀY"},
            {"NEXT PRAYER", "SOLAT BERIKUTNYA", "الصلاة القادمة", "次の礼拝", "다음 기도", "下次礼拜", "GIỜ LỄ TIẾP THEO"},
            {"TODAY'S SCHEDULE (KEMENAG RI)", "JADUAL HARI INI", "جدول اليوم", "本日のスケジュール", "오늘의 시간표", "今日时间表", "LỊCH HÔM NAY"},
            {"NEXT 5 DAYS SCHEDULE", "JADUAL 5 HARI AKAN DATANG", "جدول الأيام الخمسة القادمة", "今後5日間の予定", "향후 5일 일정", "未来5天时间表", "LỊCH 5 NGÀY TỚI"},
            {"HOURLY FORECAST (RAIN CHANCE)", "RAMALAN SETIAP JAM", "التوقعات كل ساعة", "時間ごとの予報", "시간별 예보", "逐小时预报", "DỰ BÁO THEO GIỜ"},
            {"5-DAY FORECAST", "RAMALAN 5 HARI", "توقعات 5 أيام", "5日間の予報", "5일 예보", "5天天气预报", "DỰ BÁO 5 NGÀY"},
            {"TV MONITOR · PER-APP ANALYTICS", "PEMANTAU TV · ANALITIK APLIKASI", "مراقب التلفاز · تحليلات التطبيقات", "TV モニター · アプリ別分析", "TV 모니터 · 앱별 분석", "电视监控 · 应用统计", "GIÁM SÁT TV · PHÂN TÍCH ỨNG DỤNG"},
            {"Screen Time, Storage & Data Usage", "Masa Skrin, Storan & Data", "وقت الشاشة والتخزين والبيانات", "使用時間・ストレージ・データ量", "스크린 타임·저장공간·데이터", "使用时间、存储与流量", "Thời gian dùng, Bộ nhớ & Dữ liệu"},
            {"TODAY'S SCREEN TIME", "MASA SKRIN HARI INI", "وقت الشاشة اليوم", "今日の使用時間", "오늘의 스크린 타임", "今日屏幕使用时间", "THỜI GIAN DÙNG HÔM NAY"},
            {"STB INTERNAL STORAGE", "STORAN DALAMAN STB", "التخزين الداخلي للجهاز", "本体ストレージ", "기기 내부 저장공간", "设备内部存储", "BỘ NHỚ TRONG THIẾT BỊ"},
            {"WI-FI DATA USAGE · TODAY", "DATA WI-FI · HARI INI", "بيانات Wi-Fi · اليوم", "Wi-Fi データ · 今日", "Wi-Fi 데이터 · 오늘", "Wi-Fi 流量 · 今日", "DỮ LIỆU WI-FI · HÔM NAY"},
            {"WI-FI DATA USAGE · LAST 30 DAYS", "DATA WI-FI · 30 HARI LEPAS", "بيانات Wi-Fi · آخر 30 يوماً", "Wi-Fi データ · 過去30日", "Wi-Fi 데이터 · 최근 30일", "Wi-Fi 流量 · 过去30天", "DỮ LIỆU WI-FI · 30 NGÀY QUA"},
            {"⚡ Clear Cache", "⚡ Bersihkan Cache", "⚡ مسح الذاكرة المؤقتة", "⚡ キャッシュ削除", "⚡ 캐시 정리", "⚡ 清理缓存", "⚡ Xóa bộ nhớ đệm"},
            {"Close Background Apps", "Tutup Semua Latar Belakang", "إغلاق تطبيقات الخلفية", "バックグラウンド終了", "백그라운드 앱 종료", "清理后台应用", "Đóng ứng dụng nền"},
            {"TV Show Reminders", "Peringatan Rancangan TV", "تذكيرات برامج التلفاز", "テレビ番組リマインダー", "TV 프로그램 알림", "电视节目提醒", "Nhắc nhở chương trình TV"},
            {"SPEED TEST · TV INTERNET CONNECTION", "UJI KELAJUAN · SAMBUNGAN INTERNET TV", "اختبار السرعة · اتصال الإنترنت", "スピードテスト · 回線速度測定", "속도 테스트 · TV 인터넷 연결", "网速测试 · 电视网络连接", "KIỂM TRA TỐC ĐỘ · KẾT NỐI TV"},
            {"Popup, Widget Slide & Reminder Settings", "Tetapan Pop Timbul, Slaid & Peringatan", "إعدادات النوافذ والشرائح والتذكيرات", "ポップアップ・スライド・リマインダー設定", "팝업·슬라이드·알림 설정", "弹窗、轮播与提醒设置", "Cài đặt Cửa sổ, Trình chiếu & Nhắc lịch"},
            {"CONTROL CENTER · POPUP & WIDGET SLIDE DURATIONS", "PUSAT KAWALAN · TEMPOH POP TIMBUL & SLAID", "مركز التحكم · مدة النوافذ والشرائح", "コントロールセンター · ポップアップとスライド", "제어 센터 · 팝업 및 슬라이드 시간", "控制中心 · 弹窗与轮播时长", "TRUNG TÂM ĐIỀU KHIỂN · THỜI LƯỢNG"},
            {"No notifications yet", "Tiada pemberitahuan lagi", "لا توجد إشعارات بعد", "通知はありません", "알림이 없습니다", "暂无通知", "Chưa có thông báo"},
            {"Clear All Notifications", "Padam Semua Pemberitahuan", "مسح جميع الإشعارات", "すべての通知を削除", "모든 알림 삭제", "清空所有通知", "Xóa tất cả thông báo"},
            {"No music playing", "Tiada muzik dimainkan", "لا توجد موسيقى قيد التشغيل", "再生中の曲はありません", "재생 중인 음악 없음", "暂无正在播放的音乐", "Không có nhạc đang phát"},
            {"Loading track...", "Memuatkan lagu...", "جارٍ تحميل الأغنية...", "曲を読み込み中...", "곡 불러오는 중...", "正在加载歌曲...", "Đang tải bài hát..."},
            {"SEARCHING LYRICS...", "MENCARI LIRIK...", "جارٍ البحث عن الكلمات...", "歌詞を検索中...", "가사 검색 중...", "正在搜索歌词...", "ĐANG TÌM LỜI BÀI HÁT..."},
            {"Searching music video...", "Mencari video muzik...", "جارٍ البحث عن فيديو موسيقي...", "ミュージックビデオを検索中...", "뮤직비디오 검색 중...", "正在搜索音乐视频...", "Đang tìm video ca nhạc..."},
            {"API READY", "API SEDIA", "API جاهز", "API 準備完了", "API 준비됨", "API 就绪", "API SẴN SÀNG"},
            {"NO API KEY", "TIADA KUNCI API", "لا يوجد مفتاح API", "API キー未設定", "API 키 없음", "无 API 密钥", "CHƯA CÓ KHÓA API"},
            {"✨ Gemini is thinking…", "✨ Gemini sedang berfikir…", "✨ Gemini يفكر…", "✨ Gemini が考えています…", "✨ Gemini가 생각 중입니다…", "✨ Gemini 正在思考…", "✨ Gemini đang suy nghĩ…"}
    };

    private static final String[][] PREFIXES = {
            {"Start on Boot: ", "Mula Semasa Boot: ", "التشغيل عند البدء: ", "起動時自動開始: ", "부팅 시 실행: ", "开机自启: ", "Mở khi khởi động: "},
            {"Liquid Glass Mode: ", "Mod Kaca Cecair: ", "نمط الزجاج السائل: ", "リキッドグラス: ", "리퀴드 글래스: ", "液态玻璃模式: ", "Chế độ Kính lỏng: "},
            {"Performance Mode: ", "Mod Prestasi: ", "وضع الأداء: ", "パフォーマンス: ", "성능 모드: ", "性能模式: ", "Chế độ Hiệu năng: "},
            {"Launcher Language: ", "Bahasa Pelancar: ", "لغة المشغّل: ", "ランチャー言語: ", "런처 언어: ", "启动器语言: ", "Ngôn ngữ: "},
            {"Loading ", "Memuatkan ", "جارٍ تحميل ", "読み込み中: ", "불러오는 중: ", "正在加载 ", "Đang tải "},
            {"Free ", "Baki ", "متبقي ", "空き ", "남음 ", "剩余 ", "Trống "},
            {"Used ", "Digunakan ", "مستخدم ", "使用済み ", "사용됨 ", "已用 ", "Đã dùng "},
            {"Meaning: ", "Penjelasan: ", "المعنى: ", "意味: ", "의미: ", "释义: ", "Ý nghĩa: "},
            {"DAILY VERSE  ·  ", "AYAT PILIHAN  ·  ", "آية اليوم  ·  ", "今日の一節  ·  ", "오늘의 구절  ·  ", "每日经文  ·  ", "CÂU KINH HÔM NAY  ·  "},
            {"WEATHER FORECAST · ", "RAMALAN CUACA · ", "توقعات الطقس · ", "天気予報 · ", "일기 예보 · ", "天气预报 · ", "DỰ BÁO THỜI TIẾT · "},
            {"PRAYER TIMES · OFFICIAL KEMENAG · ", "WAKTU SOLAT · RASMI · ", "مواقيت الصلاة · ", "礼拝時間 · ", "기도 시간 · ", "礼拜时间 · ", "GIỜ CẦU NGUYỆN · "},
            {"Watch on ", "Tonton di ", "شاهد على ", "視聴: ", "시청: ", "观看: ", "Xem trên "},
            {"Airing on ", "Disiarkan di ", "يُعرض على ", "配信中: ", "방영 중: ", "播出平台: ", "Phát sóng trên "},
            {" · Hold: Speed Test", " · Tahan: Uji Kelajuan", " · مطولاً: اختبار السرعة", " · 長押し: 速度テスト", " · 길게: 속도 측정", " · 长按测速", " · Giữ: Đo tốc độ"},
            {" · Auto/Wk", " · Auto/Mgg", " · تلقائي/أسبوع", " · 自動/週", " · 자동/주", " · 每周自动", " · Tự động/Tuần"},
            {" sec", " saat", " ثانية", " 秒", " 초", " 秒", " giây"},
            {" min", " minit", " دقيقة", " 分", " 분", " 分钟", " phút"},
            {" titles", " tajuk", " عنوان", " 件", " 편", " 部", " tựa"}
    };

    private static final Map<String, String[]> PHRASE_MAP = new HashMap<>(PHRASES.length * 2);
    static {
        for (String[] row : PHRASES) {
            PHRASE_MAP.put(row[0], row);
        }
    }

    private LauncherLocale() {
    }

    static Locale parse(String tag) {
        if (tag == null || !TAG.matcher(tag.trim()).matches()) return null;
        return Locale.forLanguageTag(tag.trim());
    }

    static String getOverride(Context ctx) {
        if (ctx == null) return "";
        try {
            return ctx.getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE)
                    .getString(KEY_OVERRIDE, "");
        } catch (Throwable ignored) {
            return "";
        }
    }

    static void setOverride(Context ctx, String tag) {
        if (ctx == null) return;
        SharedPreferences sp = ctx.getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE);
        SharedPreferences.Editor ed = sp.edit();
        if (tag == null || tag.trim().isEmpty()) {
            ed.remove(KEY_OVERRIDE);
        } else {
            ed.putString(KEY_OVERRIDE, tag.trim());
        }
        ed.putLong(Config.SETTINGS_REVISION_KEY, sp.getLong(Config.SETTINGS_REVISION_KEY, 0L) + 1L);
        ed.apply();
    }

    static String currentTag(Context ctx) {
        String ov = getOverride(ctx);
        if (ov != null && !ov.isEmpty()) return ov;
        try {
            Locale def = ctx.getResources().getConfiguration().locale;
            return def != null ? def.getLanguage() : "in";
        } catch (Throwable ignored) {
            return "in";
        }
    }

    static String displayName(String tag) {
        String t = tag == null ? "" : tag.trim();
        for (String[] row : CHOICES) {
            if (row[0].equalsIgnoreCase(t)) return row[1];
        }
        return t.isEmpty() ? CHOICES[0][1] : t;
    }

    static String summaryLabel(Context ctx) {
        String ov = getOverride(ctx);
        if (ov == null || ov.isEmpty()) return pick(ctx, "Otomatis", "Auto");
        return displayName(ov);
    }

    /** Returns language slot: -1=id, 0=en, 1=ms, 2=ar, 3=ja, 4=ko, 5=zh, 6=vi. */
    private static int langSlot(Context ctx) {
        String t = currentTag(ctx).toLowerCase(Locale.ROOT);
        if (t.startsWith("in") || t.startsWith("id")) return -1;
        if (t.startsWith("ms")) return 1;
        if (t.startsWith("ar")) return 2;
        if (t.startsWith("ja")) return 3;
        if (t.startsWith("ko")) return 4;
        if (t.startsWith("zh")) return 5;
        if (t.startsWith("vi")) return 6;
        return 0;
    }

    static boolean isIndonesian(Context ctx) {
        int s = langSlot(ctx);
        return s == -1 || s == 1;
    }

    /**
     * Multi-language adaptive string selector supporting ALL 8 launcher languages
     * (Indonesia, English, Melayu, Arabic, Japanese, Korean, Mandarin, Vietnamese).
     */
    static String pick(Context ctx, String idText, String enText) {
        int slot = langSlot(ctx);
        if (slot == -1) return idText;
        if (slot == 0 || enText == null) return enText != null ? enText : idText;
        String[] exact = PHRASE_MAP.get(enText);
        if (exact != null && slot < exact.length && exact[slot] != null && !exact[slot].isEmpty()) {
            return exact[slot];
        }
        for (String[] p : PREFIXES) {
            if (enText.equals(p[0]) && slot < p.length) {
                return p[slot];
            }
            if (enText.startsWith(p[0]) && slot < p.length) {
                return p[slot] + enText.substring(p[0].length());
            }
        }
        // Malay closely shares Indonesian vocabulary when an unlisted long sentence is passed
        if (slot == 1) return idText;
        return enText;
    }

    static Context wrap(Context base) {
        String tag = getOverride(base);
        if (tag == null || tag.isEmpty()) {
            tag = Config.load(base).locale;
        }
        Locale locale = parse(tag);
        if (locale == null) return base;
        Locale.setDefault(locale);
        Configuration c = new Configuration(base.getResources().getConfiguration());
        c.setLocale(locale);
        return base.createConfigurationContext(c);
    }
}
