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
    private static final Locale DEVICE_SYSTEM_LOCALE;
    static {
        Locale sys = null;
        try {
            sys = android.content.res.Resources.getSystem().getConfiguration().locale;
        } catch (Throwable ignored) {}
        DEVICE_SYSTEM_LOCALE = sys != null ? sys : Locale.getDefault();
    }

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
            {"✨ Gemini is thinking…", "✨ Gemini sedang berfikir…", "✨ Gemini يفكر…", "✨ Gemini が考えています…", "✨ Gemini가 생각 중입니다…", "✨ Gemini 正在思考…", "✨ Gemini đang suy nghĩ…"},
            // Complete remaining 8-language UI phrases (zero fallback leaks)
            {"Auto (System)", "Auto (Sistem)", "تلقائي (النظام)", "自動 (システム)", "자동 (시스템)", "自动 (跟随系统)", "Tự động (Hệ thống)"},
            {"Screen Time", "Masa Skrin", "وقت الشاشة", "スクリーンタイム", "스크린 타임", "屏幕使用时间", "Thời gian dùng"},
            {"Data Usage", "Kuota Data", "استهلاك البيانات", "データ使用量", "데이터 사용량", "流量使用", "Dữ liệu"},
            {"Permit", "Izin", "إذن", "権限", "권한", "权限", "Quyền"},
            {"permit", "izin", "إذن", "権限", "권한", "权限", "quyền"},
            {"scanning", "mengimbas", "جارٍ الفحص", "スキャン中", "스캔 중", "扫描中", "đang quét"},
            {"Refreshing...", "Menyegarkan...", "جارٍ التحديث...", "更新中...", "새로고침 중...", "正在刷新...", "Đang làm mới..."},
            {"No app usage recorded today", "Tiada penggunaan aplikasi hari ini", "لم يُسجل استخدام اليوم", "本日の使用記録はありません", "오늘 사용 기록 없음", "今日暂无使用记录", "Chưa có dữ liệu hôm nay"},
            {"No data usage recorded yet", "Tiada penggunaan data direkodkan", "لم يُسجل استهلاك بيانات بعد", "データ使用記録はありません", "데이터 사용 기록 없음", "暂无流量记录", "Chưa có dữ liệu mạng"},
            {"Press OK to enable Usage Access", "Tekan OK untuk aktifkan Akses Penggunaan", "اضغط موافق لتفعيل إذن الاستخدام", "OK で使用状況へのアクセスを許可", "OK를 눌러 사용 정보 접근 허용", "按确认键开启使用情况访问权限", "Nhấn OK để cấp quyền truy cập"},
            {"Press OK for per-app data usage", "Tekan OK untuk butiran data aplikasi", "اضغط موافق لتفاصيل استهلاك البيانات", "OK でアプリ別データ使用量を表示", "OK를 눌러 앱별 데이터 보기", "按确认键查看应用流量详情", "Nhấn OK xem dữ liệu theo ứng dụng"},
            {"Scanning Screen Time, Storage & Data...", "Mengimbas Masa Skrin, Storan & Data...", "جارٍ فحص وقت الشاشة والتخزين...", "使用時間・ストレージ・データをスキャン中...", "스크린 타임·저장공간·데이터 스캔 중...", "正在扫描使用时间、存储与流量...", "Đang quét thống kê thiết bị..."},
            {"Lite Mode active (lightweight STB rendering)", "Mod Ringan aktif (paparan ringan STB)", "الوضع الخفيف نشط (أداء سلس)", "ライトモード有効 (軽量描画)", "라이트 모드 활성 (경량 렌더링)", "轻量模式已开启 (流畅渲染)", "Đã bật Chế độ Nhẹ (mượt mà)"},
            {"Regular Mode active (full Liquid Glass effects)", "Mod Biasa aktif (kesan Kaca Cecair penuh)", "الوضع العادي نشط (تأثير الزجاج الكامل)", "通常モード有効 (フルガラス効果)", "일반 모드 활성 (전체 글래스 효과)", "标准模式已开启 (完整玻璃效果)", "Đã bật Chế độ Thường (đầy đủ hiệu ứng)"},
            {"Notification Access is not enabled", "Akses Pemberitahuan belum diaktifkan", "لم يتم تفعيل الوصول للإشعارات", "通知へのアクセスが無効です", "알림 접근 권한이 꺼져 있습니다", "尚未开启通知访问权限", "Chưa bật quyền truy cập thông báo"},
            {"Enable Notification Access", "Aktifkan Akses Pemberitahuan", "تفعيل الوصول للإشعارات", "通知アクセスを有効にする", "알림 접근 허용", "开启通知访问权限", "Bật quyền truy cập thông báo"},
            {"App notifications (WhatsApp, YouTube, system, etc.) will appear here automatically.", "Pemberitahuan aplikasi akan dipaparkan secara automatik di sini.", "ستظهر إشعارات التطبيقات هنا تلقائياً.", "アプリの通知はここに自動で表示されます。", "앱 알림이 여기에 자동으로 표시됩니다.", "应用通知将自动显示在此处。", "Thông báo ứng dụng sẽ tự động hiện ở đây."},
            {"Enable CleanYourTV notification access so incoming messages appear here.", "Aktifkan akses pemberitahuan CleanYourTV supaya mesej dipaparkan di sini.", "فعّل إذن إشعارات CleanYourTV لعرض الرسائل هنا.", "通知を表示するには CleanYourTV の通知アクセスを許可してください。", "메시지를 보려면 CleanYourTV 알림 접근을 허용하세요.", "请开启 CleanYourTV 通知权限以在此查看消息。", "Hãy bật quyền thông báo cho CleanYourTV để xem tin nhắn tại đây."},
            {"Hold OK: Wi-Fi (Speed Test) · RAM (Auto) · Screen (Ambient) · Prayer (Test)", "Tahan OK: Wi-Fi (Uji Laju) · RAM (Auto) · Skrin (Ambient) · Solat (Uji)", "مطولاً: Wi-Fi (سرعة) · RAM (تلقائي) · شاشة · صلاة", "OK長押し: Wi-Fi(速度) · RAM(自動) · 画面 · 礼拝", "OK 길게: Wi-Fi(속도) · RAM(자동) · 화면 · 기도", "长按确认: Wi-Fi(测速) · 内存(自动) · 屏幕 · 礼拜", "Giữ OK: Wi-Fi (Tốc độ) · RAM · Màn hình · Giờ lễ"},
            {"Play a song in Spotify / YouTube Music", "Mainkan lagu di Spotify / YouTube Music", "شغّل أغنية في Spotify / YouTube Music", "Spotify / YouTube Music で曲を再生", "Spotify / YouTube Music에서 노래 재생", "在 Spotify / YouTube Music 中播放歌曲", "Phát nhạc trên Spotify / YouTube Music"},
            {"Multi-Source Live: TMDB, IMDb, Apple TV, TVMaze & AniList  ·  Movies, Series & Streaming Apps", "Pelbagai Sumber: TMDB, IMDb, Apple TV, TVMaze & AniList", "مصادر متعددة: TMDB و IMDb و Apple TV و TVMaze و AniList", "マルチソース: TMDB・IMDb・Apple TV・TVMaze・AniList", "멀티소스: TMDB·IMDb·Apple TV·TVMaze·AniList", "多源实时片库: TMDB、IMDb、Apple TV、TVMaze、AniList", "Đa nguồn trực tuyến: TMDB, IMDb, Apple TV, TVMaze & AniList"},
            {"\u2039 Scroll \u203A", "\u2039 Leret \u203A", "\u2039 تمرير \u203A", "\u2039 スクロール \u203A", "\u2039 스크롤 \u203A", "\u2039 滑动 \u203A", "\u2039 Cuộn \u203A"},
            {"General Popups (RAM Boost, Files, Browser, Alerts)", "Pop Timbul Umum (RAM, Fail, Pelayar, Makluman)", "النوافذ العامة (الذاكرة، الملفات، المتصفح)", "一般ポップアップ (メモリ・ファイル・通知)", "일반 팝업 (RAM·파일·브라우저·알림)", "通用弹窗 (内存、文件、浏览器、通知)", "Cửa sổ chung (RAM, Tệp, Trình duyệt)"},
            {"Live Match Score Popups", "Pop Timbul Skor Langsung Bola", "نوافذ نتائج المباريات المباشرة", "試合ライブスコア通知", "실시간 경기 스코어 팝업", "实时赛事比分弹窗", "Thông báo tỉ số trực tiếp"},
            {"TV Show Reminder Popups", "Pop Timbul Peringatan Rancangan TV", "نوافذ تذكير برامج التلفاز", "テレビ番組リマインダー通知", "TV 프로그램 알림 팝업", "电视节目提醒弹窗", "Cửa sổ nhắc lịch TV"},
            {"BMKG Earthquake Alert Popups", "Pop Timbul Amaran Gempa BMKG", "تنبيهات الزلازل BMKG", "BMKG 地震速報ポップアップ", "BMKG 지진 경보 팝업", "BMKG 地震预警弹窗", "Cảnh báo động đất BMKG"},
            {"Prayer Time Popups (Adhan & Test)", "Pop Timbul Waktu Solat (Azan & Uji)", "نوافذ مواقيت الصلاة والأذان", "礼拝時間ポップアップ", "기도 시간 팝업", "礼拜时间弹窗", "Thông báo giờ cầu nguyện"},
            {"MovieHub Widget Slide Duration", "Tempoh Slaid Widget MovieHub", "مدة شريحة ويدجت الأفلام", "映画ウィジェットのスライド間隔", "영화 위젯 슬라이드 시간", "影视小组件轮播时长", "Thời lượng trượt MovieHub"},
            {"TV Monitor Widget Slide Duration", "Tempoh Slaid Widget Pemantau TV", "مدة شريحة ويدجت مراقب التلفاز", "TV モニターのスライド間隔", "TV 모니터 슬라이드 시간", "电视监控小组件轮播时长", "Thời lượng trượt Giám sát TV"},
            {"Prayer Widget Slide Duration (All 4 Slides)", "Tempoh Slaid Widget Solat (Semua 4 Slaid)", "مدة شرائح ويدجت الصلاة (الـ 4 شرائح)", "礼拝ウィジェットのスライド間隔 (全4枚)", "기도 위젯 슬라이드 시간 (전체 4장)", "礼拜小组件轮播时长 (全部4页)", "Thời lượng trượt Giờ lễ (4 trang)"},
            {"Pre-Show Reminder Alert (Minutes Before)", "Peringatan Sebelum Siaran (Minit Awal)", "التنبيه قبل العرض (بالدقائق)", "番組開始前の事前通知 (分前)", "방송 시작 전 알림 (분 전)", "开播前提前提醒 (分钟)", "Nhắc trước giờ phát sóng (phút)"},
            {"Quick Preset:", "Pratetap Pantas:", "إعداد سريع:", "クイック設定:", "빠른 설정:", "快捷预设:", "Đặt nhanh:"},
            {"TV SHOW REMINDERS", "PERINGATAN RANCANGAN TV", "تذكيرات برامج التلفاز", "テレビ番組リマインダー", "TV 프로그램 알림", "电视节目提醒", "NHẮC LỊCH TV"},
            {"WIDGET SLIDE DURATIONS (GAME DAY IN GAME DAY APP)", "TEMPOH SLAID WIDGET", "مدة شرائح الويدجت", "ウィジェットのスライド間隔", "위젯 슬라이드 전환 시간", "小组件轮播间隔", "THỜI LƯỢNG TRƯỢT TIỆN ÍCH"},
            {"OK: Open  ·  Down (✕): Close App  ·  Hold OK: Info & Force Stop", "OK: Buka · Bawah (✕): Tutup · Tahan OK: Maklumat", "موافق: فتح · أسفل (✕): إغلاق · مطولاً: معلومات", "OK: 開く · 下(✕): 終了 · 長押し: 情報", "OK: 열기 · 아래(✕): 닫기 · 길게: 정보", "确认: 打开 · 下键(✕): 关闭 · 长按: 详情", "OK: Mở · Xuống (✕): Đóng · Giữ OK: Chi tiết"},
            {"OK on LIVE: Open Sparkle TV  ·  OK on Upcoming: Set Reminder", "OK di LIVE: Buka Sparkle TV · OK Akan Datang: Peringatan", "موافق للمباشر: فتح Sparkle TV · للقادم: تذكير", "ライブでOK: 視聴 · 予定でOK: リマインダー", "생방송 OK: 시청 · 예정 OK: 알림 설정", "按确认观看直播 · 按确认预约即将播出", "OK kênh LIVE: Mở TV · OK sắp chiếu: Đặt nhắc"},
            {"TV PROGRAM GUIDE · LIVE & UPCOMING (WIB)", "PANDUAN ACARA TV · LANGSUNG & AKAN DATANG", "دليل البرامج التلفزيونية · مباشر وقادم", "テレビ番組表 · 放送中・今後の予定", "TV 편성표 · 실시간 및 예정 방송", "电视节目指南 · 正在播出与预告", "LỊCH PHÁT SÓNG TV · TRỰC TIẾP & SẮP CHIẾU"},
            {"Connection failed · Check TV Wi-Fi / LAN network", "Sambungan gagal · Semak Wi-Fi / LAN TV", "فشل الاتصال · تحقق من شبكة Wi-Fi / LAN", "接続失敗 · TV の Wi-Fi / LAN を確認", "연결 실패 · TV Wi-Fi / LAN 확인", "连接失败 · 请检查电视 Wi-Fi / 有线网络", "Kết nối thất bại · Kiểm tra Wi-Fi / LAN"},
            {"Step 1/3 · Measuring latency (Ping & Jitter)...", "Langkah 1/3 · Mengukur kependaman (Ping & Jitter)...", "الخطوة 1/3 · قياس زمن الاستجابة (Ping & Jitter)...", "ステップ 1/3 · 遅延を測定中 (Ping・Jitter)...", "1/3단계 · 지연 시간 측정 중 (Ping & Jitter)...", "第 1/3 步 · 正在测量延迟 (Ping 与抖动)...", "Bước 1/3 · Đang đo độ trễ (Ping & Jitter)..."},
            {"Step 2/3 · Measuring download speed (~6.5 sec)...", "Langkah 2/3 · Mengukur kelajuan muat turun...", "الخطوة 2/3 · قياس سرعة التنزيل...", "ステップ 2/3 · ダウンロード速度を測定中...", "2/3단계 · 다운로드 속도 측정 중...", "第 2/3 步 · 正在测量下载速度...", "Bước 2/3 · Đang đo tốc độ tải xuống..."},
            {"Step 3/3 · Measuring upload speed (~5.5 sec)...", "Langkah 3/3 · Mengukur kelajuan muat naik...", "الخطوة 3/3 · قياس سرعة الرفع...", "ステップ 3/3 · アップロード速度を測定中...", "3/3단계 · 업로드 속도 측정 중...", "第 3/3 步 · 正在测量上传速度...", "Bước 3/3 · Đang đo tốc độ tải lên..."},
            {"No upcoming matches scheduled.", "Tiada perlawanan dalam jadual terdekat.", "لا توجد مباريات مجدولة قريباً.", "直近の試合予定はありません。", "예정된 경기가 없습니다.", "近期暂无比赛赛程。", "Chưa có lịch thi đấu sắp tới."},
            {"TRENDING TODAY", "TRENDING HARI INI", "الرائج اليوم", "今日のトレンド", "오늘의 인기", "今日热门", "THỊNH HÀNH HÔM NAY"},
            {"AIRING TODAY", "SIARAN HARI INI", "يُعرض اليوم", "本日放送", "오늘 방영", "今日播出", "PHÁT SÓNG HÔM NAY"},
            {"AIRING ANIME", "ANIME SIARAN", "أنمي يُعرض حالياً", "放送中アニメ", "방영 중 애니", "连载新番", "ANIME ĐANG CHIẾU"},
            {"NEW SERIES AIRING", "SIRI TERKINI", "مسلسلات جديدة", "新作ドラマ放送中", "신작 시리즈 방영", "新剧热播", "SERIES MỚI PHÁT SÓNG"},
            {"APPLE TV TOP", "TOP APPLE TV", "الأفضل على Apple TV", "Apple TV 人気", "Apple TV 인기", "Apple TV 热门", "TOP APPLE TV"},
            {"SEARCH RESULT", "HASIL CARIAN", "نتائج البحث", "検索結果", "검색 결과", "搜索结果", "KẾT QUẢ TÌM KIẾM"},
            {"Indonesian Movies", "Filem Indonesia", "أفلام إندونيسية", "インドネシア映画", "인도네시아 영화", "印尼电影", "Phim Indonesia"},
            {"Indonesian Horror", "Seram Indonesia", "رعب إندونيسي", "インドネシアホラー", "인도네시아 공포", "印尼恐怖片", "Kinh dị Indonesia"},
            {"ID Comedy & Drama", "Komedi & Drama ID", "كوميديا ودراما", "コメディ・ドラマ", "코미디·드라마", "喜剧与剧情", "Hài & Chính kịch"},
            {"Latest ID Releases", "Keluaran ID Terkini", "أحدث الإصدارات", "最新リリース", "최신 개봉작", "最新发布", "Mới phát hành"},
            {"Indonesian Series", "Siri Indonesia", "مسلسلات إندونيسية", "インドネシアドラマ", "인도네시아 시리즈", "印尼剧集", "Series Indonesia"},
            {"K-Drama", "Drama Korea", "دراما كورية", "韓国ドラマ", "한국 드라마", "韩剧", "Phim Hàn Quốc"},
            {"Action & Sci-Fi", "Aksi & Sci-Fi", "أكشن وخيال علمي", "アクション・SF", "액션·SF", "动作与科幻", "Hành động & Viễn tưởng"},
            {"Upcoming", "Akan Datang", "قريباً", "公開予定", "개봉 예정", "即将上映", "Sắp chiếu"},
            {"AniList Airing", "AniList Siaran", "AniList مباشر", "AniList 放送中", "AniList 방영중", "AniList 新番", "AniList Đang chiếu"},
            {"Available on Apple TV", "Tersedia di Apple TV", "متوفر على Apple TV", "Apple TV で配信中", "Apple TV에서 시청 가능", "Apple TV 现正热映", "Có trên Apple TV"},
            {"Currently Airing Anime", "Anime Sedang Disiarkan", "أنمي يُعرض حالياً", "現在放送中のアニメ", "현재 방영 중인 애니", "正在连载动漫", "Anime đang phát sóng"},
            {"IMDb / Cinemeta Catalog", "Katalog IMDb / Cinemeta", "دليل IMDb / Cinemeta", "IMDb / Cinemeta カタログ", "IMDb / Cinemeta 카탈로그", "IMDb / Cinemeta 片库", "Danh mục IMDb / Cinemeta"},
            {"New Episode Today", "Episod Baharu Hari Ini", "حلقة جديدة اليوم", "本日新エピソード", "오늘 새 에피소드", "今日更新剧集", "Tập mới hôm nay"},
            {"Loading TV schedule", "Memuatkan jadual TV", "جارٍ تحميل جدول التلفاز", "テレビ番組表を読み込み中", "TV 편성표 불러오는 중", "正在加载电视节目表", "Đang tải lịch phát sóng TV"},
            {"Wait briefly on Home until EPG finishes downloading, then reopen.", "Tunggu sebentar di Utama sehingga EPG selesai dimuat turun, kemudian buka semula.", "انتظر قليلاً في الرئيسية حتى يكتمل تنزيل الدليل ثم أعد الفتح.", "ホーム画面で番組表の取得が完了するまでお待ちください。", "홈에서 EPG 다운로드가 완료될 때까지 잠시 후 다시 열어주세요.", "请在主页稍候片刻待节目表下载完成后重新打开。", "Vui lòng đợi ở Màn hình chính tải xong EPG rồi mở lại."},
            {" shows today · Press Right to pick a show", " rancangan hari ini · Tekan Kanan untuk pilih", " برامج اليوم · اضغط يمين للاختيار", " 件の番組 · 右キーで番組を選択", "개 방송 · 오른쪽 키로 선택", " 个节目 · 按右键选择节目", " chương trình hôm nay · Nhấn Phải để chọn"},
            {"ON AIR · Press OK to watch on Sparkle TV", "SEDANG BERSIARAN · OK untuk tonton di Sparkle TV", "يُبث الآن · موافق للمشاهدة في Sparkle TV", "放送中 · OK で Sparkle TV を開く", "방송 중 · OK로 Sparkle TV 시청", "正在播出 · 按确认在 Sparkle TV 观看", "ĐANG PHÁT · Nhấn OK để xem trên Sparkle TV"},
            {"Upcoming · Press OK to set reminder", "Akan datang · OK untuk pasang peringatan", "قادم · موافق لضبط التذكير", "放送予定 · OK でリマインダー設定", "방송 예정 · OK로 알림 설정", "即将播出 · 按确认设置提醒", "Sắp chiếu · Nhấn OK để đặt lời nhắc"},
            {"+ REMIND", "+ INGATKAN", "+ تذكير", "+ 通知", "+ 알림", "+ 提醒", "+ NHẮC"},
            {"Reminder set: ", "Peringatan ditetapkan: ", "تم ضبط التذكير: ", "リマインダー設定: ", "알림 설정됨: ", "已设置提醒: ", "Đã đặt lời nhắc: "},
            {"SCREEN TIME · TODAY", "MASA SKRIN · HARI INI", "وقت الشاشة · اليوم", "画面使用時間 · 今日", "화면 사용 시간 · 오늘", "屏幕使用时间 · 今日", "THỜI GIAN MÀN HÌNH · HÔM NAY"},
            {"Loading...", "Memuatkan...", "جارٍ التحميل...", "読み込み中...", "불러오는 중...", "加载中...", "Đang tải..."},
            {"s", "s", "ث", "秒", "초", "秒", "g"}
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
            {" titles", " tajuk", " عنوان", " 件", " 편", " 部", " tựa"},
            {" leagues", " liga", " دوريات", " リーグ", " 리그", " 联赛", " giải"},
            {" active", " aktif", " نشط", " 件有効", "개 활성", " 个启用", " đang bật"},
            {" CHANNELS", " SALURAN", " قناة", " チャンネル", " 채널", " 个频道", " KÊNH"},
            {" km/h", " km/j", " كم/س", " km/h", " km/h", " 公里/时", " km/giờ"},
            {"  ·  Scroll down for more", "  ·  Tatal ke bawah untuk lagi", "  ·  مرر للأسفل للمزيد", "  ·  下にスクロールしてさらに表示", "  ·  아래로 스크롤하여 더 보기", "  ·  向下滚动加载更多", "  ·  Cuộn xuống xem thêm"},
            {" notifications · OK open · Hold/× clear", " pemberitahuan · OK buka", " إشعارات · موافق للفتح", " 件の通知 · OKで開く", "개 알림 · OK 열기", " 条通知 · 确认打开", " thông báo · OK để mở"},
            {" MB  ·  Sorted by most recently used", " MB  ·  Disusun mengikut terkini", " MB · مرتبة حسب الأحدث", " MB · 最近使用順", " MB · 최근 사용순", " MB · 按最近使用排序", " MB · Sắp xếp gần đây nhất"},
            {"HOLIDAYS & EVENTS (", "CUTI & ACARA (", "العطلات والمناسبات (", "祝日・イベント (", "공휴일 및 일정 (", "节假日与日程 (", "NGÀY LỄ & SỰ KIỆN ("},
            {"Available RAM: ", "RAM tersedia: ", "الذاكرة المتاحة: ", "空きメモリ: ", "사용 가능 RAM: ", "可用内存: ", "RAM khả dụng: "},
            {"Failed to load ", "Gagal memuatkan ", "فشل تحميل ", "読み込み失敗: ", "불러오기 실패: ", "加载失败: ", "Tải thất bại: "},
            {"No data for ", "Tiada data untuk ", "لا توجد بيانات لـ ", "データなし: ", "데이터 없음: ", "暂无数据: ", "Không có dữ liệu cho "},
            {"Rent/Buy on ", "Sewa/Beli di ", "استئجار/شراء على ", "レンタル/購入: ", "대여/구매: ", "租借/购买: ", "Thuê/Mua trên "},
            {"Feels like ", "Terasa ", "الإحساس ", "体感 ", "체감 ", "体感 ", "Cảm giác "},
            {"Humidity ", "Kelembapan ", "الرطوبة ", "湿度 ", "습도 ", "湿度 ", "Độ ẩm "},
            {"Wind ", "Angin ", "الرياح ", "風速 ", "바람 ", "风速 ", "Gió "},
            {"Sunrise  ", "Terbit  ", "الشروق  ", "日の出  ", "일출  ", "日出  ", "Bình minh  "},
            {"Sunset  ", "Terbenam  ", "الغروب  ", "日の入り  ", "일몰  ", "日落  ", "Hoàng hôn  "}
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
        if (tag == null) return null;
        String clean = tag.trim();
        if (clean.isEmpty() || !TAG.matcher(clean).matches()) return null;
        String low = clean.toLowerCase(Locale.ROOT);
        if (low.equals("in") || low.equals("id")) return new Locale("in", "ID");
        if (low.equals("ms")) return new Locale("ms", "MY");
        if (low.equals("zh-cn") || low.equals("zh")) return Locale.SIMPLIFIED_CHINESE;
        if (low.equals("ja")) return Locale.JAPANESE;
        if (low.equals("ko")) return Locale.KOREAN;
        if (low.equals("vi")) return new Locale("vi", "VN");
        if (low.equals("ar")) return new Locale("ar");
        if (low.equals("en")) return Locale.ENGLISH;
        return Locale.forLanguageTag(clean);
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
        // Immediately invalidate locale-dependent caches so MovieHub & Home refresh in the new language
        TmdbCatalog.invalidateCacheForLocaleChange(ctx);
    }

    static String currentTag(Context ctx) {
        String ov = getOverride(ctx);
        if (ov != null && !ov.isEmpty()) return ov;
        try {
            return DEVICE_SYSTEM_LOCALE != null ? DEVICE_SYSTEM_LOCALE.getLanguage() : "in";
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
        if (locale == null) {
            // Restore true device system locale so switching back to Auto never stays stuck on a previous override!
            locale = DEVICE_SYSTEM_LOCALE;
        }
        Locale.setDefault(locale);
        Configuration c = new Configuration(base.getResources().getConfiguration());
        c.setLocale(locale);
        c.setLayoutDirection(locale);
        return base.createConfigurationContext(c);
    }
}
