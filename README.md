# Mini-TCP over UDP — فاز دوم پروژهٔ شبکه‌های کامپیوتری

پیاده‌سازی آموزشی یک پروتکل انتقال فایل قابل‌اعتماد روی UDP با Java.
این پروژه مستقل از TCP سیستم‌عامل، مدیریت اتصال، ACK، ارسال مجدد، کنترل ازدحام و کنترل جریان را انجام می‌دهد.
هر چهار حالت `raw`، `stop_and_wait`، `gbn` و `sr` در همان Sender و Receiver قابل اجرا هستند.

## ۱. پیش‌نیاز و ساختار

- JDK 21 (نسخه‌ای که تست شده است)؛ IntelliJ IDEA یا ترمینال.
- بدون Maven، Gradle، JUnit و هیچ کتابخانهٔ خارجی. نمودارها با Java2D و داشبورد با Swing ساخته می‌شوند.
- فایل `sample.bin` (512000 بایت) برای تست‌های اصلی سند پروژه است.
- فایل `flow_sample.bin` (6007 بایت) برای نمایش سریع کنترل جریان و قطعهٔ آخر کوتاه است.

```text
src/
  main/java/
    packet/          MiniTcpPacket, Flags, ChecksumUtil
    channel/         ChannelSimulator, LossCorruptionSimulator
    conn/            ReceiverHandshake, ConnectionState
    transfer/        TransferProtocol (metadata, report, MSS, SHA-256)
    sender/          MiniTcpSender, StopAndWaitSender, GbnSender,
                     SelectiveRepeatSender, RenoState, RttEstimator, ...
    receiver/        MiniTcpReceiver, FileReceiver, GbnReceiverEngine, ...
    congestion/      RenoStateAdapter, TahoeController, CongestionController
    cli/             SenderMain, ReceiverMain, SenderConsole,
                     CommandParser, TransferRunner, TransferResult
    visualization/   CwndHistory, CwndPlotter, ComparisonPlotter, LiveDashboard, ...
    demo/            نمونه‌ها و SmokeTest
  test/java/
    manual/          GbnStandaloneTest, Level4EndToEndTest
    tests/           Stage6SelfTest, FinalAcceptanceTest
sample.bin
flow_sample.bin
run-tests.sh / run-tests.bat
test_results.txt
TEST_SUMMARY.md
cwnd_plot.png, tahoe_vs_reno.png, dashboard.png
LICENSE
```

## ۲. اجرای پروژه در IntelliJ

1. ZIP را Extract کنید. پوشهٔ اصلی را با File → Open باز کنید (نه فقط src).
2. در File → Project Structure → Project، SDK نصب‌شدهٔ JDK 21 را انتخاب کنید.
   اگر نصب نیست از Download JDK استفاده کنید. در Modules، مسیر `src/main/java`
   باید Sources و `src/test/java` باید Test Sources باشد.
3. از Run → Edit Configurations دو Application بسازید:

| تنظیم | Receiver | Sender |
| --- | --- | --- |
| Name | Receiver | Sender |
| Main class | `cli.ReceiverMain` | `cli.SenderMain` |
| Program arguments | `9000 received` | `127.0.0.1 9000 71` |
| Working directory | ریشهٔ پروژه (محل sample.bin) | ریشهٔ پروژه |
| Module/JDK | ماژول پروژه / JDK 21 | ماژول پروژه / JDK 21 |

4. اول Receiver را Run کنید و باز نگه دارید؛ سپس Sender را Run کنید.
   پس از پیام `Enter command:` در کنسول Sender، فرمان‌های پایین را وارد کنید.
5. هر فایل دریافتی با نام `recv_<filename>` در پوشهٔ خروجی Receiver ذخیره می‌شود.
   انتقال مجدد همان نام، فایل قبلی را جایگزین می‌کند. در پایان Receiver را با Stop متوقف کنید.

## ۳. اجرا از ترمینال

از ریشهٔ پروژه، ابتدا اسکریپت تست را اجرا کنید. علاوه بر اجرای تست‌ها،
این اسکریپت‌ها کلاس‌های Java را در `build/classes` کامپایل می‌کنند.

**Windows (PowerShell):**
```powershell
.\run-tests.bat
```

**Linux / macOS:**
```bash
bash run-tests.sh
```

بعد از کامپایل، در ترمینال اول:
```text
java -cp build/classes cli.ReceiverMain 9000 received
```
و در ترمینال دوم:
```text
java -cp build/classes cli.SenderMain 127.0.0.1 9000 71
```

آرگومان سوم Sender اختیاری و seed شبیه‌ساز است. بدون آن خطای کانال تصادفی است.
اجرای `cli.ReceiverMain` و `cli.SenderMain` بدون آرگومان نیز به‌ترتیب روی پورت 9000 و 127.0.0.1:9000 کار می‌کند.
اگر Receiver و Sender روی دو دستگاه هستند به‌جای localhost از IP واقعی Receiver استفاده کنید.

## ۴. دستورات Sender و تست‌های اجباری

```text
send <file> <mode> <loss> <corrupt> <delay_ms> <reorder>
plot
compare_sr <file> <loss> <delay_ms>
compare_cc <file> <loss> <delay_ms>
dashboard on
dashboard off
exit
```

loss، corrupt و reorder احتمال بین 0 و 1 هستند؛ delay_ms عدد صحیح بین 0 و 60000 است.
برای مسیر فایل دارای فاصله، از کوتیشن استفاده کنید. seed ثابت به تکرارپذیری انتخاب‌های تصادفی کمک می‌کند،
اما ترتیب رخدادهای شبکه و زمان‌ها ممکن است کمی متفاوت باشند.

| تست | ورودی Sender | نتیجه مورد انتظار |
| --- | --- | --- |
| T1 | `send sample.bin raw 0.1 0 0 0` | MISMATCH در صورت Loss، بدون retransmission |
| T2 | `send sample.bin gbn 0 0 0 0` | MATCH، handshake و FIN، بدون retransmission |
| T3 | `send sample.bin stop_and_wait 0.1 0 10 0` | LOSS، TIMEOUT، retransmission، MATCH |
| T4 | `send sample.bin stop_and_wait 0 0.1 10 0` | CORRUPT، checksum error، retransmission، MATCH |
| T5 | `send sample.bin gbn 0.05 0 20 0` | pipelining، retransmission، MATCH |
| T6 | `send sample.bin gbn 0 0 10 0.1` | out-of-order، duplicate ACK، MATCH |
| T7 | `send sample.bin gbn 0.05 0 15 0` | Fast Retransmit و MATCH |
| T8 | `plot` بلافاصله بعد از T7 | cwnd_plot.png شامل تاریخچه واقعی پنجره |
| T9 | Receiver را Stop کنید؛ `send sample.bin gbn 0 0 0 0` | CONNECTION_ERROR بعد از تعداد محدود تلاش |
| T10 | `send missing.bin gbn 0 0 0 0` سپس `exit` | INVALID_INPUT و سپس Bye. |

T1 عمداً عدم قابلیت اطمینان raw را نشان می‌دهد؛ MISMATCH در T1 نتیجهٔ صحیح تست است،
نه خراب بودن برنامه. در حالت‌های قابل‌اعتماد، MATCH به معنی برابری اندازه و SHA-256 فایل‌هاست.

## ۵. قابلیت‌های امتیازی

### B1 — Flow Control و Zero Window Probe

Receiver را برای این نمایش با آرگومان‌های `9000 received 1000 120` اجرا کنید.
یعنی ظرفیت بافر 1000 بایت و هر 120 میلی‌ثانیه خواندن یک قطعه توسط application.
در Sender:
```text
send flow_sample.bin gbn 0 0 10 0
```
در کنسول پیام‌های pausing، probe و resuming را مشاهده کنید. انتظار: MATCH با 7 قطعهٔ DATA و بدون ارسال مجدد DATA.
فیلد window در پاسخ‌ها فضای آزاد بافر بر حسب بایت است؛ GBN دادهٔ جدید را در حد min(cwnd, rwnd) می‌فرستد.
Probe یک بستهٔ کنترلی بدون payload است، در فایل نوشته نمی‌شود و در شمار DATA حساب نمی‌شود.
پارامترهای اختیاری Receiver: ظرفیت بافر از 1000 تا 16000000 بایت و تأخیر خواندن از 0 تا 5000 میلی‌ثانیه.
برای بقیه تست‌ها Receiver را با ظرفیت/سرعت پیش‌فرض (`9000 received`) دوباره اجرا کنید.

### B2 — Selective Repeat

```text
send sample.bin sr 0.05 0 20 0
compare_sr sample.bin 0.05 20
```
SR دارای پنجرهٔ 16 قطعه‌ای، ACK مستقل و deadline برای هر قطعه است.
Receiver قطعه‌های خارج از ترتیب را در بافر محدود نگه می‌دارد و فقط وقتی شکاف پر شد آنها را به ترتیب می‌نویسد.
برای قطعهٔ مورد انتظار، فضای بافر رزرو می‌شود تا بن‌بست ایجاد نشود.
برخلاف GBN، فقط قطعه‌های تأییدنشده و منقضی‌شده دوباره ارسال می‌شوند.
`compare_sr` دو انتقال واقعی GBN و SR را با seed و شرایط خطای یکسان اجرا می‌کند و Goodput آنها را گزارش می‌دهد.
کمتر بودن retransmission لزوماً به معنی Goodput بیشتر در هر سناریو نیست.

### B3 — مقایسه TCP Tahoe و Reno

```text
compare_cc sample.bin 0.03 20
```
دو انتقال واقعی روی همان GBN، با الگوریتم‌های Reno و Tahoe و seed مقایسهٔ ثابت 2026.
برای هر شمارهٔ منطقی قطعه و شمارهٔ تلاش، تصمیم loss/corruption یکسان است،
حتی اگر ترتیب ارسال دو الگوریتم فرق کند. خروجی زمان، Goodput، retransmissions و Integrity هر انتقال
و تصویر `tahoe_vs_reno.png` با یک مقیاس مشترک زمان/cwnd را نشان می‌دهد.
Reno پس از سه duplicate ACK به Fast Recovery می‌رود؛ Tahoe در همان شرایط به 1 MSS برمی‌گردد.

### B4 — داشبورد زنده

```text
dashboard on
send sample.bin gbn 0.05 0 20 0
dashboard off
```
پنجرهٔ Swing هنگام انتقال، cwnd، ssthresh و Throughput واقعی را به‌روزرسانی می‌کند.
پس از انتقال یک snapshot با نام `dashboard.png` نیز ذخیره می‌شود.
در محیط بدون نمایشگر (headless)، داده‌برداری زنده و تولید PNG همچنان انجام می‌شود اما پنجره باز نمی‌شود.
برای مشاهدهٔ پنجره در دفاع، در IntelliJ روی دسکتاپ خود اجرا کنید و برنامه را با `-Djava.awt.headless=true` اجرا نکنید.

## ۶. توضیح فنی کوتاه

- **Packet:** سرآیند اصلی شامل seq_num (4 bytes)، ack_num (4)، flags (1)، window (4)، payload_len (2)
  و Internet checksum (2) است. نسخهٔ اولیهٔ پروژه یک بایت padding بین طول و checksum دارد
  تا فیلد checksum روی مرز زوج قرار بگیرد؛ بنابراین سرآیند پیاده‌سازی 18 بایت است. این قالب حفظ شده است.
  Checksum کل header و payload را پوشش می‌دهد.
- **Connection:** SYN → SYN/ACK → ACK و سپس metadata، DATA، END/report و FIN. شمارهٔ یک قطعه
  برابر ISN+1+index است، نه موقعیت بایتی فایل.
- **Control extension:** META=0x10، END=0x20، PROBE=0x40، SR_ACK=0x80 (همراه ACK)
  و ABORT=0x44. ABORT برای آزاد کردن نشست ناقص استفاده می‌شود، به DATA مربوط نیست.
- **Channel:** شبیه‌سازی Loss و Corruption پس از تشکیل checksum، Delay و Reorder با ارسال asynchronous؛
  پیام‌های کنترلی از Loss/Corruption شبیه‌سازی‌شده جدا هستند.
- **Stop-and-Wait:** هر بار یک قطعه؛ اگر ACK تا زمان RTO نرسد همان قطعه دوباره ارسال می‌شود.
- **GBN:** send_base، next_seq، یک تایمر پنجره و ACK تجمعی. Receiver قطعه‌های خارج از ترتیب را نمی‌پذیرد
  و ACK شمارهٔ بعدی مورد انتظار را تکرار می‌کند. پس از سه duplicate ACK، Fast Retransmit قطعهٔ اولِ گم‌شده؛
  در Timeout، پنجرهٔ تأییدنشده دوباره ارسال می‌شود. از ورود دادهٔ جدید به شکاف شناخته‌شده جلوگیری می‌شود.
- **Reno:** شروع 1 MSS و ssthresh=16 MSS؛ Slow Start، Congestion Avoidance، Fast Recovery و Timeout.
  آستانه در رخداد ازدحام max(floor(cwnd/2), MSS) بر حسب بایت است. ACK جدید خروج از Fast Recovery را انجام می‌دهد.
- **RTT/RTO:** نمونه‌گیری فقط از بستهٔ بازفرست‌نشده (Karn)، EstRTT و DevRTT هموار،
  RTO تطبیقی و backoff در Timeout؛ با پیشرفت ACK، backoff پاک می‌شود.
- **Integrity:** Sender گزارش طول و SHA-256 واقعی Receiver را از شبکه دریافت می‌کند و با فایل مبدأ می‌سنجد.
  فایل نهایی Receiver فقط بعد از تکمیل ساخته می‌شود؛ در انتقال raw داده‌های گم‌شده بازفرست نمی‌شوند.
- **Metrics:** Completion Time از اولین تلاش DATA تا دریافت END/report است (بدون handshake و FIN).
  Throughput = مجموع بایت Payload تلاش‌شده / 1024 / زمان؛ Goodput = بایت واقعی ذخیره‌شده / 1024 / زمان.
  تعداد DATA شامل تلاش‌های ناموفق کانال و بازفرست‌هاست؛ control و probe جزو DATA محسوب نمی‌شوند.

## ۷. اجرای مجدد تست‌ها و محتویات تحویل

`run-tests.bat` یا `bash run-tests.sh` هر بار همهٔ سورس‌ها را کامپایل و پنج برنامهٔ تست را اجرا می‌کند.
در صورت شکست assertion یا کامپایل، exit code غیرصفر می‌دهد. خروجی واقعی در `test_results.txt` و
تصاویر اجرای جدید در `evidence/` ذخیره می‌شوند. گزارش خلاصهٔ اجرای همراه ZIP در `TEST_SUMMARY.md` است.
تست‌ها از UDP واقعی روی loopback، پورت آزاد، فایل‌های موقت و SHA-256 استفاده می‌کنند.
تست‌های موجود حفظ شده‌اند و FinalAcceptanceTest معیارهای T1–T10، B1–B4 و موارد مرزی را بررسی می‌کند.

## ۸. تقسیم کار برای دفاع

| مرحله | نفر اول | نفر دوم |
| --- | --- | --- |
| M1/M2 | Packet codec، UDP Sender، Delay/Reorder | Checksum، UDP Receiver، Loss/Corruption |
| M3 | Handshake فرستنده، پایان اتصال گیرنده | Handshake گیرنده، پایان اتصال فرستنده |
| M4 | Stop-and-Wait Sender، Timeout، RTT/RTO و Karn | دریافت و ACK، دریافت فایل، Integrity و raw |
| M5 | GBN Receiver و Cumulative ACK | GBN Sender، Sliding Window و Fast Retransmit |
| M6 | Reno، cwnd/ssthresh و واکنش به ACK/Timeout | ثبت تاریخچه cwnd، نمودار و plot |
| M7 | رویدادهای انتقال، شمارنده‌ها و RTT/RTO | Parser، حلقه فرمان، Completion Time، Throughput و Goodput |
| B1 | اعمال پنجره و Probe در Sender | بافر محدود و اعلام rwnd در Receiver |
| B2 | Reorder Buffer و بازچینی در Receiver | ACK مستقل، تایمر و بازفرست جداگانه در SR Sender |
| B3 | قوانین Tahoe | فرمان compare_cc، شرایط خطای یکسان، نمودار و مقایسه |
| B4 | رویدادهای زنده از موتور انتقال | داشبورد Swing و فرمان dashboard on/off |
| تست‌های پذیرش | T1/T3/T6/T8/T10 | T2/T4/T5/T7/T9 |

این جدول مطابق تقسیم وظایف رودمپ قبلی است و برای مرور و ارائهٔ نسخهٔ یکپارچه آورده شده؛
آن را با سهم واقعی هر عضو و commitهای واقعی تطبیق دهید. اصلاحات نهایی و قابلیت‌های تکمیلی
در همین نسخه یکپارچه شده‌اند؛ جدول ادعای نویسندگی یا انجام مستقل آن‌ها نیست.

## ۹. دامنهٔ پروژه

Mini-TCP یک پروتکل آموزشی است، نه پیاده‌سازی کامل TCP استاندارد.
Receiver یک نشست فعال در هر لحظه دارد، فایل هم‌نام را جایگزین می‌کند و رمزنگاری/احراز هویت ندارد.
برای استفادهٔ آموزشی روی localhost یا شبکهٔ آزمایشگاه طراحی شده است.
