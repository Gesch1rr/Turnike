# Edge case kataloğu

Her satırın bir kimliği var ve kimlik değişmez. Satırların hepsi kodda karşılanır ve her kimlik için adı o kimlikle başlayan en az bir test yazılır (`INV_01_...`).

Test sütunu: birim = Spring'siz, DB = gerçek PostgreSQL, yarış = aynı anda çalışan thread'ler, HTTP = uçtan istek, E2E = bütün sistem ayakta, kaos = bir parça öldürülerek.

## GEN: herkesin uyduğu kurallar

GEN-10, GEN-11 ve GEN-12'yi her modül kendi uçları ve işleri için ayrıca test eder.

| ID | Durum | Beklenen davranış | Test |
| --- | --- | --- | --- |
| GEN-01 | JVM Türkçe locale ile açılır, `"ID".toLowerCase()` sonucu `ıd` olur | Bütün büyük/küçük harf dönüşümleri `Locale.ROOT` alır. Test takımı bir kez de `-Duser.language=tr` ile koşar | birim |
| GEN-02 | Sunucunun saat dilimi UTC değil | Java'da `Instant`, veritabanında `timestamptz`, JSON'da `Z` ile biten ISO-8601. `LocalDateTime` kullanımı ArchUnit ile yasak | birim |
| GEN-03 | İki instance'ın saati birkaç saniye farklı | Sonuç bozulmaz. Her geçiş koşullu UPDATE'tir ve etkilenen satır sayısı kontrol edilir | yarış |
| GEN-04 | `Instant` nanosaniye tutar, PostgreSQL mikrosaniye | `Clock` bean'i mikrosaniyeye yuvarlar, yazılan ve okunan değer eşit çıkar | DB |
| GEN-05 | Bağlantı havuzu dolu, 2 saniyede bağlantı alınamadı; ya da veritabanına ulaşılamıyor | 503 `BUSY` ve `Retry-After: 1`. Yığın izi dışarı çıkmaz | HTTP |
| GEN-06 | Deadlock (40P01) ya da kilit zaman aşımı (55P03) | Transaction 20–100 ms rastgele beklemeyle en çok 3 kez tekrarlanır (toplam 4 deneme), olmazsa 503 `BUSY`. PSP çağrısı tekrarın dışında kalır | DB |
| GEN-07 | Yabancı anahtarlı satır eklenirken üst satır başka transaction'da kilitli | Ekleme beklemez, çünkü kilitler `FOR NO KEY UPDATE` ile alınır | yarış |
| GEN-08 | Bozuk JSON, yanlış tip, eksik alan | 400 `VALIDATION_FAILED`, hatalı alan adları döner. Gelen değer loglanmaz | HTTP |
| GEN-09 | İstekte bilinmeyen fazladan alan var | Yok sayılır. PSP webhook'a yeni alan eklerse sistem bozulmaz | HTTP |
| GEN-10 | Kullanıcı başkasının rezervasyonunu, siparişini ya da biletini ister | 404 `NOT_FOUND`. Kaydın var olduğu bilgisi sızmaz | HTTP |
| GEN-11 | İki instance aynı zamanlanmış işi aynı anda çalıştırır | Her kayıt bir kez işlenir, koşullu UPDATE ya da kilitle (`SKIP LOCKED`) | yarış |
| GEN-12 | Bir işin aldığı 50 kayıttan biri hata verir | Diğer 49 kayıt işlenir, her kayıt kendi transaction'ındadır. Hata sayacı artar | DB |
| GEN-13 | SIGTERM istek ortasında gelir | Yeni istek alınmaz, süren istekler 20 saniyede biter | kaos |
| GEN-14 | Uygulama `kill -9` ile ölür | Yarım transaction geri alınır. PSP'ye gitmiş ödemeleri mutabakat işi toplar | kaos |
| GEN-15 | İzin verilmeyen bir kökten tarayıcı isteği gelir | CORS başlığı dönmez. İzinli kök ayarlanmamışsa hiçbir isteğe dönmez, ayarda `*` varsa uygulama açılmaz | HTTP |
| GEN-16 | API şeması ayarı kapalı (varsayılan) | `/v3/api-docs` ve `/swagger-ui.html` 401 döner, şema sızmaz | HTTP |
| GEN-17 | Ayrı kökten yönetici etkinlik günceller | Ön istek `PUT`'a izin verir | HTTP |

## AUTH: kayıt ve giriş

| ID | Durum | Beklenen davranış | Test |
| --- | --- | --- | --- |
| AUTH-01 | `Ali@X.com` ile kayıtlı kullanıcı `ali@x.com` ile kaydolur | Baştaki ve sondaki boşluk atılır, `Locale.ROOT` ile küçültülür, 409 `EMAIL_TAKEN` | DB |
| AUTH-02 | Aynı e-posta ile iki kayıt isteği aynı anda gelir | Biri 201, diğeri 409. 500 dönmez | yarış |
| AUTH-03 | Şifre 72 bayttan uzun; `ş` iki bayt sayılır | 400. Alt sınır 8 karakter, üst sınır karakterle değil baytla ölçülür | birim |
| AUTH-04 | Olmayan e-posta ya da yanlış şifre | İkisinde de aynı 401 `BAD_CREDENTIALS`, cevap metni de aynı | HTTP |
| AUTH-05 | Token satın almanın ortasında biter | Rezervasyon ve sipariş kullanıcı kimliğine bağlıdır, yeniden giriş yapan kullanıcı kaldığı yerden sürdürür | E2E |
| AUTH-06 | İmzası bozuk, süresi geçmiş, `alg: none` yazan ya da başka `iss` taşıyan token | 401 `UNAUTHENTICATED` | HTTP |
| AUTH-07 | Kayıt isteğinde `"role": "ADMIN"` var | Alan yok sayılır, hesap USER olur | HTTP |
| AUTH-08 | Aynı IP ve e-posta için dakikada 5'ten fazla giriş, ya da aynı IP'den dakikada 20'den fazla giriş ve kayıt | 429 `RATE_LIMITED` ve `Retry-After`. Redis kapalıysa sınır kopya başına yerel uygulanır, `ratelimit.fallback` artar | HTTP |
| AUTH-09 | İki instance aynı anda ilk kez açılır, ikisi de ilk admin hesabını oluşturmaya çalışır | Hesap bir kez oluşur (`ON CONFLICT DO NOTHING`). Sistemde ADMIN varsa değişkenler okunmaz. E-posta USER olarak kayıtlıysa uygulama açıklayıcı hatayla durur | yarış |
| AUTH-10 | İki sekme aynı refresh token'la aynı anda yeniler | Biri 200, diğeri 401 `INVALID_REFRESH_TOKEN`, oturumlar kapanmaz | yarış |
| AUTH-11 | Döndürülmüş refresh token pencere (10 sn) geçtikten sonra yeniden gelir | 401, kullanıcının bütün refresh token'ları iptal edilir | HTTP |
| AUTH-12 | Süresi dolmuş, iptal edilmiş, bilinmeyen ya da eksik refresh token | Hepsinde aynı 401 `INVALID_REFRESH_TOKEN` | HTTP |
| AUTH-13 | Çıkış iki kez ya da çerezsiz çağrılır | 204, çıkıştan sonra aynı çerezle yenileme 401 | HTTP |
| AUTH-14 | Temizlik işi | Yalnız süresi dolmuş satırları siler, iptal edilmiş ama süresi dolmamış satır kalır | DB |

## CAT: etkinlik

| ID | Durum | Beklenen davranış | Test |
| --- | --- | --- | --- |
| CAT-01 | Satış açılışı kapanıştan sonra, kapanış başlangıçtan sonra ya da başlangıç geçmişte | 400 `VALIDATION_FAILED` | HTTP |
| CAT-02 | Koltuğu olmayan etkinlik yayınlanır | 409 `EVENT_HAS_NO_SEATS`. Kontrolü inventory'nin uyguladığı `PublishGuard` yapar | DB |
| CAT-03 | Yayınlanmış etkinliğin tarihi, fiyatı ya da koltuk planı değiştirilir | 409 `EVENT_NOT_EDITABLE`. v1'de yayından sonra yalnız iptal var | HTTP |
| CAT-04 | İki admin aynı anda iptal eder | İkisi de 200 alır, `event.cancelled` bir kez yazılır. İptal edilmiş etkinliği yayınlamak 409 `EVENT_NOT_EDITABLE` | yarış |
| CAT-05 | DRAFT etkinlik herkese açık uçtan istenir | 404 `NOT_FOUND`. Admin ucunda görünür | HTTP |
| CAT-06 | Etkinlik iptali ile ödeme onayı aynı ana denk gelir | Sonuçta PAID sipariş kalmaz: onay önce biterse iptal tüketicisi iade açar, iptal önce biterse ödeme iade edilir | yarış |
| CAT-07 | Başlamış etkinlik iptal edilir | 409 `EVENT_ALREADY_STARTED` | HTTP |
| CAT-08 | İstek tam satış açılışında ya da tam kapanışında gelir | Aralık `[açılış, kapanış)`: açılış anı içeride, kapanış anı dışarıda. Sunucu saati geçerlidir | birim |
| CAT-09 | Aynı saatte başlayan etkinlikler sayfa sınırına denk gelir | Sayfalama `(starts_at, id)` ile yapılır, kayıt atlanmaz ve tekrarlanmaz | DB |
| CAT-10 | Koltuk planı yüklenirken etkinlik yayınlanır | İki işlem etkinlik satırında sıraya girer. Plan ya yayından önce yazılır ya da 409 `EVENT_NOT_EDITABLE` alır, yayından sonra koltuk eklenmez | yarış |
| CAT-11 | Etkinlik düzenlenirken başka admin yayınlar | Düzenleme önce etkinlik satırını kilitler. Yayınlanmış etkinlik DRAFT durumuna geri dönmez, geç kalan düzenleme 409 `EVENT_NOT_EDITABLE` alır | yarış |

## INV: koltuk ve rezervasyon

| ID | Durum | Beklenen davranış | Test |
| --- | --- | --- | --- |
| INV-01 | 1.000 kullanıcı aynı koltuğa aynı anda basar | 1 istek 201, 999 istek 409. 500 yok. Kapı kapalıysa havuz kuyruğunda 2 saniyeyi aşan istek 503 BUSY alabilir | yarış |
| INV-02 | A `[1,2,3]`, B `[3,4]` ister | Ya hep ya hiç. Kaybedenin elinde tek koltuk bile kalmaz | yarış |
| INV-03 | A `[1,2]`, B `[2,1]` ister | Deadlock olmaz, her turda tam olarak biri alır. İkisi birden 409 almaz | yarış |
| INV-04 | Kullanıcı düğmeye çift basar, iki istek aynı koltukları ister | İkisi de aynı `holdId` ile döner (201 ve 200). Süre uzamaz | yarış |
| INV-05 | Canlı rezervasyonu olan kullanıcı aynı etkinlikte başka koltuk ister | 409 `ACTIVE_HOLD_EXISTS`, gövdede mevcut `holdId` | yarış |
| INV-06 | Cevap yolda kaybolur, istemci 1 saniye sonra aynı isteği yineler | Kapı anahtarı aynı kullanıcıda olduğu için geçer, 200 ve aynı rezervasyon döner | HTTP |
| INV-07 | 4 koltuğu onaylanmak üzere olan kullanıcı aynı anda 3 koltuk daha ister (limit 6) | Limit hiçbir sırada aşılmaz: `ACTIVE_HOLD_EXISTS` ya da `SEAT_LIMIT_EXCEEDED` | yarış |
| INV-08 | Rezervasyon süresi dolmuş, temizlik işi henüz çalışmamış | Koltuk başka kullanıcı tarafından hemen alınabilir. Temizlik işi tam o anda çalışıyorsa istek tekrar denenir, boş koltuk için 409 dönmez | DB |
| INV-09 | Kullanıcının kendi süresi dolmuş rezervasyonu hâlâ ACTIVE yazıyor | Yeni isteği engellemez, aynı transaction'da EXPIRED yapılır | DB |
| INV-10 | Eski rezervasyonun bir koltuğu başkasına geçti, sonra temizlik işi eski rezervasyonu işler | Yalnız `hold_id` değeri hâlâ eskiyi gösteren koltuklar boşalır | DB |
| INV-11 | Sürenin bittiği anda sahibi sipariş verir, başkası aynı koltuğu ister | Tek kazanan olur: ya sipariş ya yeni rezervasyon. Kaybeden 409 alır | yarış |
| INV-12 | Siparişe bağlanmış rezervasyonun ilk 10 dakikası doldu | Koltuk düşmez. Siparişe bağlı koltuğu yalnız sipariş akışı bırakır (`hold_expires_at` NULL) | DB |
| INV-13 | Rezervasyon iki kez bırakılır; ya da siparişe bağlıyken bırakılır | İlk iki istek 204, kapı anahtarı da silinir ve başkası koltuğu beklemeden alır. Siparişe bağlıysa 409 `HOLD_IN_CHECKOUT` | HTTP |
| INV-14 | Boş liste, tekrarlı ID ya da 10'dan uzun liste | 400, veritabanına gidilmez. 10'u geçmeyen ama etkinlik limitini aşan liste 409 SEAT_LIMIT_EXCEEDED | HTTP |
| INV-15 | Listede başka etkinliğin koltuğu var | 422 `SEAT_NOT_IN_EVENT`, diğer koltuklar da alınmaz | DB |
| INV-16 | Redis kapalı | Kapı atlanır, veritabanı aynı garantiyi verir. Her Redis komutu isteği en çok 100 ms bekletir, `gate.bypassed` artar | kaos |
| INV-17 | Uygulama kapıyı aldıktan sonra ölür | Anahtar 5 saniyede kendi düşer, koltuk kilitli kalmaz | DB |
| INV-18 | Kapı alındı ama transaction limit yüzünden geri alındı | Anahtar silinir, bir sonraki kullanıcı beklemez | DB |
| INV-19 | A'nın kapı süresi dolar, B kapıyı alır, sonra A'nın temizliği çalışır | A yalnız kendi değerini taşıyan anahtarı siler, B'ninki durur. İkisi de veritabanına ulaşırsa tek kazanan orada seçilir | yarış |
| INV-20 | Koltuk haritası 1 saniye bayat, kullanıcı dolu koltuğa basar | 409 `SEAT_UNAVAILABLE`, gövdede alınamayan koltuk ID'leri. Koltuk son 5 saniyede alındıysa isteği kapı keser, cevap 409 `SEAT_CONTENDED` olur | HTTP |
| INV-21 | Harita önbelleği boşken 1.000 istek gelir | Instance başına veritabanına 1 sorgu gider | yarış |
| INV-22 | Rezervasyon ile ödeme arasında satış kapanır | Rezervasyon geçerli kalır, ödeme tamamlanabilir | DB |
| INV-23 | İptal edilen etkinlikte rezervasyon denenir | 409 `EVENT_NOT_ON_SALE`. İptalle yarışıp yazılmış rezervasyon siparişe dönemez, 10 dakikada düşer | yarış |
| INV-24 | BLOCKED koltuk istenir | 409 `SEAT_UNAVAILABLE` | DB |
| INV-25 | Koltuk planında aynı koltuk iki kez ya da fiyatı 0 olan koltuk var | 422 `SEAT_PLAN_INVALID`, hatalı satırlar listelenir, hiçbir koltuk yazılmaz | DB |
| INV-26 | 20.000 koltukluk plan yüklenir | Toplu eklenir, tek transaction, 10 saniyenin altında | DB |
| INV-27 | Kullanıcı 10 saniyede 10'dan fazla rezervasyon isteği atar | 429 `RATE_LIMITED` | HTTP |
| INV-28 | Kullanıcının cihaz saati yanlış | Cevapta `expiresAt` yanında `remainingSeconds` döner, geri sayım ona göre yapılır | HTTP |
| INV-29 | DRAFT etkinliğe koltuk planı ikinci kez yüklenir | Yeni plan eskisinin yerine geçer, 500 dönmez | DB |
| INV-30 | İstemci elindeki haritanın etiketiyle (`If-None-Match`) haritayı yeniden ister | Harita değişmediyse 304 ve boş gövde, değiştiyse 200 ve yeni etiket | HTTP |
| INV-31 | Haritayı isteyen istemci gzip kabul etmiyor ya da `gzip;q=0` yazıyor | Ham JSON döner, `Content-Encoding` yazılmaz | HTTP |
| INV-32 | Satış açılmadan rezervasyon istenir | 409 `EVENT_NOT_ON_SALE`. Kapı anahtarı yazılmaz, transaction açılmaz. Önbellek dolu olsa da açılış anında istek kabul edilir | HTTP |
| INV-33 | Harita açıkken koltuk tutulur ya da süresi dolar | Bağlı istemci en geç 2 saniyede `seats` olayı alır | HTTP |
| INV-34 | Akış açıkken etkinlik iptal edilir | `closed` ve bağlantı kapanır | HTTP |
| INV-35 | Kopyada açık akış sınırı dolu | 503 `BUSY`; kopan istemci yer açar | HTTP |
| INV-36 | Bir istemci veriyi okumuyor | Diğerleri olayları gecikmeden alır | HTTP |

## ORD: sipariş

| ID | Durum | Beklenen davranış | Test |
| --- | --- | --- | --- |
| ORD-01 | Aynı `holdId` ile 8 sipariş isteği aynı anda gelir | Tek sipariş oluşur, hepsi aynı `orderId` ile döner | yarış |
| ORD-02 | Süresi dolmuş ya da bırakılmış rezervasyonla sipariş verilir | 409 `HOLD_EXPIRED` | DB |
| ORD-03 | Rezervasyonun bitmesine 10 saniye kala sipariş verilir | Ödeme süresi `max(rezervasyon bitişi, şimdi + 5 dk)`. Süre yalnız bir kez uzar | birim |
| ORD-04 | Sipariş toplamı | `order_item` fiyat ve koltuk adını kopyalar, toplam satırların toplamıdır. Toplama `Math.addExact` ile yapılır | birim |
| ORD-05 | Aynı `holdId` ile, kapanmış sipariş varken tekrar istek gelir | Yeni sipariş açılmaz, mevcut sipariş son durumuyla döner | DB |
| ORD-06 | Kullanıcı ödeme beklerken iptal eder, PSP'de açık deneme var | Koltuk hemen boşalır, `order.closed` ile deneme PSP'de iptal edilir. Para yine de çekilirse `LATE_PAYMENT` iadesi açılır | E2E |
| ORD-07 | Kullanıcı iptale basarken ödeme onaylanır | İstek `expectedStatus` taşır. Durum değiştiyse 409 `ORDER_STATE_CHANGED` ve güncel durum döner; ödenmiş sipariş yanlışlıkla iade edilmez. PENDING_PAYMENT ve PAID dışında bir değer 400 alır | yarış |
| ORD-08 | Ödenmiş sipariş, etkinliğe tam 24 saat kala iptal edilir | 409 `REFUND_WINDOW_CLOSED`. İptal için `şimdi < başlangıç - 24 saat` olmalı | birim |
| ORD-09 | Ödenmiş sipariş iki kez iptal edilir | İkinci istek 200 ve aynı durum. Tek iade oluşur | yarış |
| ORD-10 | İptal edilen koltuk hemen başkasına satılır | Eski bilet VOID, yeni bilet VALID | DB |
| ORD-11 | Etkinlik iptalinde 5.000 sipariş işlenirken uygulama ölür | Mesaj yeniden gelir, işlenmiş siparişler atlanır, kalanlar tamamlanır | kaos |
| ORD-12 | Etkinlik iptal edildiğinde sipariş ödeme bekliyor | Sipariş CANCELLED olur. Sonradan gelen tahsilat `EVENT_CANCELLED` ile iade edilir | DB |
| ORD-13 | Onay sırasında satılacak koltuk sayısı tutmaz ya da canlı bilet kısıtı patlar | Transaction geri alınır. Ayrı transaction'da `SEAT_CONFLICT` iadesi açılır, sipariş CANCELLED olur, ERROR log ve `invariant.violation` | DB |
| ORD-14 | Süre dolması ile onay aynı ana denk gelir | Sipariş satırı kilidi sıraya sokar. EXPIRED kazandıysa para iade edilir, PAID kazandıysa süre işi dokunmaz | yarış |
| ORD-15 | Etkinlik iptalinde bazı biletler kapıda okutulmuş | USED biletler de VOID olur, bütün siparişler iade edilir | DB |
| ORD-16 | Etkinlik iptalinde bir sipariş her seferinde hata verir | Diğer siparişler işlenir, hata sonda yeniden fırlatılır, mesaj tekrar gelir | DB |

## TIC: bilet

| ID | Durum | Beklenen davranış | Test |
| --- | --- | --- | --- |
| TIC-01 | Onay aynı ödeme için iki kez çağrılır | Sipariş satırı başına tek bilet | DB |
| TIC-02 | Bilet kodu tahmin edilmeye çalışılır | `SecureRandom` ile 128 bit, Base32, 26 karakter. Kod loglanmaz, adres satırında taşınmaz | birim |
| TIC-03 | Aynı bilet 20 kapıda aynı anda okutulur | 1 kapı 200, 19 kapı 409 `TICKET_ALREADY_USED` ve ilk okutma saati | yarış |
| TIC-04 | İptal edilmiş bilet ya da başka etkinliğin bileti okutulur | 409 `TICKET_VOID` ya da `WRONG_EVENT` | HTTP |
| TIC-05 | Bilet etkinliğe 3 saatten fazla varken okutulur | 409 `CHECKIN_NOT_OPEN` | birim |
| TIC-06 | Bilet okutulurken kullanıcı iade ister | Pencereler kesişmez: iade 24 saat kala kapanır, giriş 3 saat kala açılır | birim |
| TIC-07 | Ödenmemiş siparişin biletleri istenir | 200 ve boş liste | HTTP |

## PAY: ödeme ve iade

| ID | Durum | Beklenen davranış | Test |
| --- | --- | --- | --- |
| PAY-01 | Ödeme düğmesine çift basılır, `Idempotency-Key` aynı | Tek deneme, PSP'de tek kayıt, iki istek aynı attemptId ile döner. İlki sürerken gelen ikinci istek 202 görebilir | yarış |
| PAY-02 | Açık deneme varken farklı anahtarla ikinci ödeme gelir | 409 `PAYMENT_IN_PROGRESS` | yarış |
| PAY-03 | Aynı anahtar farklı kartla gelir; anahtar hiç yok; anahtar 8–64 karakter dışında | 422 `IDEMPOTENCY_KEY_REUSED`; 400 `IDEMPOTENCY_KEY_REQUIRED`; 400 VALIDATION_FAILED | HTTP |
| PAY-04 | PSP parayı çeker ama cevap zaman aşımına uğrar | İstemciye 202, deneme INITIATED kalır. Webhook ya da mutabakat siparişi PAID yapar | E2E |
| PAY-05 | PSP isteği hiç almamış | Mutabakat 30 saniye sonra referansla iptal çağırır, PSP iptal kaydı bırakır, deneme CANCELLED olur. Geç kalan istek artık para çekemez | DB |
| PAY-06 | Uygulama deneme kaydından sonra, PSP çağrısından önce ölür | PAY-05 ile aynı yol | kaos |
| PAY-07 | Uygulama PSP cevabını alıp yazamadan ölür | Mutabakat PSP'den okur ve onaylar | kaos |
| PAY-08 | Webhook, HTTP cevabından önce gelir | Deneme `merchantReference` ile bulunur ve işlenir. Sonradan gelen cevap durumu değiştirmez, webhook'ta olmayan ret nedenini tamamlar | DB |
| PAY-09 | Aynı webhook 20 kez aynı anda gelir | Bir kez işlenir, hepsi 200 | yarış |
| PAY-10 | Aynı tahsilat farklı `eventId` ile tekrar gelir | Deneme zaten CAPTURED, sonuç IGNORED | DB |
| PAY-11 | CAPTURED sonrasında geç kalmış PENDING ya da DECLINED gelir | Durum geri gitmez | birim |
| PAY-12 | İmza yanlış, gövde değiştirilmiş ya da zaman damgası 5 dakikadan eski | 401 `BAD_SIGNATURE`, kayıt oluşmaz. İmza ham gövde üzerinden, sabit süreli karşılaştırmayla doğrulanır | HTTP |
| PAY-13 | Bilinmeyen `merchantReference` | 200 ve `UNKNOWN_REFERENCE` kaydı. PSP sonsuza kadar denemesin diye hata dönülmez | HTTP |
| PAY-14 | Kart reddedilir | Deneme DECLINED, sipariş açık kalır, kullanıcı başka kart dener. Sipariş başına en çok 5 deneme, sonra 409 `TOO_MANY_PAYMENT_ATTEMPTS` | HTTP |
| PAY-15 | Sipariş süresi dolduktan sonra para gelir | `LATE_PAYMENT` iadesi. Koltuk geri alınmaya çalışılmaz | DB |
| PAY-16 | İptal sayılmış ilk deneme de, ikinci deneme de para çeker | İlk işlenen siparişi öder, diğeri `DUPLICATE_PAYMENT` ile iade edilir | DB |
| PAY-17 | Çekilen tutar siparişten farklı | Onaylanmaz, çekilen tutar kadar `AMOUNT_MISMATCH` iadesi, ERROR log. Sipariş süresi dolana kadar açık kalır | DB |
| PAY-18 | Süre dolduğunda açık ödeme denemesi var | 30 saniye beklenir, sonra PSP'de iptal denenir. PSP "çekildi" derse sipariş PAID, "iptal" derse EXPIRED | DB |
| PAY-19 | Süre doldu, açık deneme var ve PSP cevap vermiyor | Bitişten 2 dakika sonra sipariş EXPIRED olur, koltuk boşalır. Deneme açık kalır, mutabakat sürer. İlk 10 çağrıdan hiç cevap gelmezse kalanlar için PSP'ye sorulmaz, yüzlerce sipariş birikse de süre uzamaz | DB |
| PAY-20 | Süre geçmiş ama sipariş hâlâ PENDING_PAYMENT iken tahsilat gelir | Kabul edilir, koltuklar hâlâ kullanıcınındır | DB |
| PAY-21 | Süre bittikten sonra yeni ödeme denenir | 409 `ORDER_EXPIRED`. İş siparişi kapattıktan sonra 409 `ORDER_CLOSED` | HTTP |
| PAY-22 | PSP tamamen kapalı, 50 istek zaten bekliyor | 51. istek 503 `PAYMENT_UNAVAILABLE` alır, deneme kaydı oluşmaz | HTTP |
| PAY-23 | PSP'ye istek 3 saniye sürer | O sırada veritabanı bağlantısı tutulmaz | DB |
| PAY-24 | İade çağrısı hata alır | 1, 5, 15 dk, 1 ve 6 saat sonra yeniden denenir. PSP kapalıyken sıradaki iadelerin hakkı harcanmaz. 6. hatada `MANUAL_REVIEW`. Admin ucu try_count değerini sıfırlayıp yeniden başlatır | birim |
| PAY-25 | İade PSP'de gerçekleşir ama cevap kaybolur | Aynı `Idempotency-Key` ile tekrar edilir, PSP ikinci kez iade etmez | DB |
| PAY-26 | `order.refund-requested` mesajı iki kez gelir | `UNIQUE(attempt_id)` sayesinde tek iade | DB |
| PAY-27 | DECLINED ya da CANCELLED yazılmış denemeye sonradan CAPTURED gelir | CAPTURED kazanır. Sipariş hâlâ bekliyorsa onaylanır, değilse iade edilir | DB |
| PAY-28 | Kart token'ı | Loga, veritabanına, hata mesajına yazılmaz. Yalnız SHA-256 özeti saklanır | birim |
| PAY-29 | İade isteği tüketicisi ile aynı ödemenin geç webhook'u aynı anda çalışır | Deadlock olmaz: ikisi de önce sipariş satırını kilitler | yarış |
| PAY-30 | Deneme 24 saat sonuçsuz kalır | `needs_review` işaretlenir, metrik artar, sorgulama günde bire iner | DB |
| PAY-31 | `order.refund-requested` mesajı kaybolur ya da DLQ'ya düşer | `RefundJob`, 5 dakikadır iade kaydı olmayan REFUND_PENDING siparişe kaydı kendisi açar. Önde yüzlerce sipariş iadesini bekliyor olsa da hepsi taranır. Mesaj sonradan gelirse ikinci iade oluşmaz | DB |
| PAY-32 | Webhook'un son tekrarı ilk gönderimden 12 dakika sonra gelir | PSP her denemeyi yeni zaman damgasıyla imzalar, istek kabul edilir | HTTP |
| PAY-33 | Müşteri zamanında öder, uygulama cevabı alamadan 3 dakika kapalı kalır | Açılışta süre işi mutabakattan önce çalışsa da önce PSP'ye sorar. Sipariş PAID olur, koltuk kaybedilmez | DB |

## MSG: mesajlaşma

| ID | Durum | Beklenen davranış | Test |
| --- | --- | --- | --- |
| MSG-01 | RabbitMQ kapalıyken sipariş onaylanır | Onay başarılı. Olay outbox'ta bekler, broker gelince gider | kaos |
| MSG-02 | İş transaction'ı geri alınır | Olay hiç yayınlanmaz | DB |
| MSG-03 | Mesaj yayınlandı, `published_at` yazılamadan uygulama öldü | 30 saniye sonra ikinci kez yayınlanır, tüketiciler zarar görmez | DB |
| MSG-04 | Aynı mesaj iki tüketiciye aynı anda düşer | Durum değiştiren tüketicide koşullu UPDATE, e-postada `processed_message` ikinciyi eler | yarış |
| MSG-05 | Mesajlar sırasız gelir | Tüketici güncel durumu veritabanından okur, mesajı yalnız tetik sayar | DB |
| MSG-06 | Çözülemeyen gövde ya da bilinmeyen `type` | Tekrar denenmez, doğrudan DLQ'ya gider | DB |
| MSG-07 | Tüketici geçici hata alır | 1, 5, 15 saniye arayla 3 tekrar, sonra DLQ. `dlq.depth` metriği | DB |
| MSG-08 | Outbox'taki bir kayıt sürekli hata verir | Diğer kayıtlar akmaya devam eder, hatalı kayıt `next_try_at` ile ertelenir | DB |
| MSG-09 | Yönlendirme anahtarının kuyruğu yok | Broker mesajı geri çevirir, kayıt yayınlanmış sayılmaz | DB |
| MSG-10 | Outbox büyür | Yayınlanmış kayıtlar 7 gün, `processed_message` 14 gün sonra 1.000'lik parçalarla silinir | DB |

## NOT: e-posta

| ID | Durum | Beklenen davranış | Test |
| --- | --- | --- | --- |
| NOT-01 | SMTP kapalı | Sipariş PAID kalır. Mesaj tekrar denenir, sonra DLQ'ya gider | kaos |
| NOT-02 | E-posta gitti, onay yazılamadan uygulama öldü | İkinci e-posta gidebilir. Bu risk kabul edildi, e-postanın hiç gitmemesinden iyidir | DB |
| NOT-03 | Bilet e-postası sıradayken sipariş iade edildi | Güncel durum PAID değilse bilet e-postası gönderilmez | DB |
| NOT-04 | Etkinlik adında `<script>` ya da Türkçe karakter var | HTML kaçışı uygulanır, konu ve gövde UTF-8 gider | birim |
| NOT-05 | SMTP sunucusu bağlantıyı açıp cevap vermez | 3 saniyede zaman aşımı olur. Veritabanı bağlantısı 10 saniye sınırına takılmaz, aynı e-posta tekrar tekrar gitmez | DB |

## Değişmez kurallar

`invariants.sql` tek sorguyla on dört kuralı kontrol eder. Sıfır satır dönmeli; dönen her satır bir ihlaldir. Her DB, yarış ve uçtan uca testten sonra çalışır, yük sürerken de çağrılabilir. `:now` parametresi testte Clock bean'inden gelir.

| Kural | Satır dönerse anlamı |
| --- | --- |
| K01 | Bir koltukta birden fazla geçerli bilet var, yani çift satış |
| K02 | Satılmış koltuğun bileti ya da ödenmiş siparişi yok |
| K03 | Geçerli biletin koltuğu SOLD değil ya da siparişi PAID değil |
| K04 | PAID siparişin ödemesi eksik, tutarı farklı ya da iadesi açılmış |
| K05 | Çekilmiş para ne bir siparişe bağlı ne de iade ediliyor |
| K06 | HELD koltuğun canlı rezervasyonu yok |
| K07 | Siparişin koltuk sayısı rezervasyondakiyle tutmuyor |
| K08 | Kapanmış sipariş hâlâ koltuk tutuyor |
| K09 | Kişi başı koltuk limiti aşılmış |
| K10 | Sipariş toplamı satırların toplamına eşit değil |
| K11 | Kasa tutmuyor: tahsilat, ödenmiş siparişlerle iadelerin toplamına eşit değil |
| K12 | İade isteği kaybolmuş: REFUND_PENDING sipariş 10 dakikadır iade kaydı bekliyor |
| K13 | Ödeme süresi 5 dakikadan uzun zaman önce bitmiş sipariş hâlâ PENDING_PAYMENT, koltukları takılı |
| K14 | Etkinlik 5 dakikadan uzun zaman önce iptal edilmiş, siparişi hâlâ PAID |
