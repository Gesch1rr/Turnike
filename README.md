# Turnike

[English](README.en.md)

[![CI](https://github.com/Gesch1rr/Turnike/actions/workflows/ci.yml/badge.svg)](https://github.com/Gesch1rr/Turnike/actions/workflows/ci.yml)
[![Uçtan uca](https://github.com/Gesch1rr/Turnike/actions/workflows/e2e.yml/badge.svg)](https://github.com/Gesch1rr/Turnike/actions/workflows/e2e.yml)

Turnike, numaralı koltuklu etkinlikler için bir bilet satış backend'idir. Kullanıcı haritadan koltuk seçer, koltuk 10 dakika boyunca ona ayrılır, ödeme alınınca bilet e-postayla gönderilir ve kapıda okutulur.

Proje iki soruya odaklanır: Binlerce kişi aynı koltuğa bastığında koltuk nasıl yalnızca bir kez satılır? Ödeme servisi yanıt vermediğinde ya da sunucu işlemin ortasında kapandığında para nasıl kaybolmaz? Spring Boot ile modüler monolit olarak geliştirilmiş bir portfolyo projesidir.

## Öne çıkanlar

- **Çift satış yok.** Aynı koltuğa 1.000 kullanıcı aynı anda istek gönderdiğinde 1 kullanıcı koltuğu alır, 999 kullanıcı `409` yanıtı alır.
- **Kayıp ödeme yok.** Tahsil edilen her tutar ya ödenmiş bir siparişe ya da bir iadeye bağlanır.
- **Arızaya dayanıklı.** PostgreSQL, Redis, RabbitMQ, ödeme servisi, e-posta sunucusu ve uygulamanın kendisi yük altındayken durdurulmuş, öldürülmüş ya da dondurulmuştur. Dokuz kaos senaryosunun tamamı veri tutarlılığı denetiminden geçmiştir.
- **Uzun süreli yükte kararlı.** 30 dakikalık sabit yükte 22.708 sipariş ödenmiş, bellek kullanımı değişmemiştir.
- **Testlerle korunur.** 72 birim, 280 entegrasyon ve 13 uçtan uca test vardır. Ele alınan 148 durum tek tek listelenmiştir.

## Mimari

```mermaid
flowchart LR
    Kullanici([Kullanıcı]) --> App[Turnike]
    App -->|koltuk, sipariş, ödeme, outbox| PG[(PostgreSQL)]
    App -->|ön kapı, istek sınırı| Redis[(Redis)]
    App <-->|olaylar| MQ[(RabbitMQ)]
    App <-->|tahsilat, iade, webhook| PSP[Ödeme servisi]
    App -->|bilet e-postası| Mail[E-posta sunucusu]
```

Bir satın alma şu adımlardan geçer:

```mermaid
sequenceDiagram
    actor K as Kullanıcı
    participant T as Turnike
    participant DB as PostgreSQL
    participant P as Ödeme servisi
    participant Q as RabbitMQ
    K->>T: Koltukları seçer
    T->>DB: Koltukları 10 dakika ayırır
    K->>T: Sipariş açar ve öder
    T->>DB: Ödeme denemesini kaydeder
    T->>P: Tahsilat ister
    P-->>T: Sonuç
    T->>DB: Tek transaction: sipariş ödendi, koltuk satıldı, bilet ve olay yazıldı
    T-->>K: Ödeme onayı
    T->>Q: Olayı yayınlar
    Q->>T: Bilet e-postası gönderilir
```

Modüller `com.bilet` altındaki paketlerdir. Her modül dışarıya yalnızca `api` paketini açar.

| Modül | Sorumluluk | Kullandığı modüller |
| --- | --- | --- |
| `identity` | Kayıt, giriş, oturum yenileme | - |
| `catalog` | Etkinlik oluşturma, yayınlama, iptal | `messaging` |
| `inventory` | Koltuk planı, koltuk haritası, rezervasyon | `catalog` |
| `order` | Sipariş, onay, iptal | `messaging`, `catalog`, `inventory`, `ticketing` |
| `payment` | Ödeme, webhook, mutabakat, iade | `messaging`, `order` |
| `ticketing` | Bilet üretimi, kapı kontrolü | `catalog` |
| `notification` | Bilet ve iade e-postaları | `messaging`, `identity`, `catalog`, `order`, `ticketing`, `payment` |
| `messaging` | Outbox, kuyruklar, işlenmiş mesaj kayıtları | - |
| `common` | Hata modeli, güvenlik, istek sınırı | - |

Tüm modüller ayrıca `common` modülünü kullanabilir. ArchUnit testleri bu tabloyu denetler: izinsiz bir bağımlılık ya da döngü derlemeyi durdurur. Depodaki `fake-psp`, ödeme servisini taklit eden ayrı bir uygulamadır.

## Tasarım kararları

1. **Koltuğun sahibini veritabanı belirler.** Rezervasyon, koltuk satırlarını id sırasıyla `FOR NO KEY UPDATE NOWAIT` ile kilitler ve aynı sorguda günceller. İstenen koltukların biri bile alınamazsa işlem tümüyle geri alınır. Kısmi benzersiz indeks de bir koltuğa ikinci bir geçerli bilet yazılmasını engeller.

2. **Redis yalnızca ön kapıdır.** Koltuk için yarışan isteklerin çoğu bir Lua betiğiyle veritabanına ulaşmadan reddedilir. Bu, 1.000 kullanıcılı testte veritabanı transaction sayısını %29 azaltmıştır. Redis çökerse kapı atlanır, doğruluk PostgreSQL'de kaldığı için satış sürer. İstek sınırını bu sırada her uygulama kopyası kendi belleğinde uygular.

3. **Satışta olmayan etkinlik en başta reddedilir.** Satış açılmadan gelen rezervasyon isteği Redis'e ve transaction'a ulaşmaz, 1 saniye önbellekte tutulan satış saatlerine bakılarak `409` alır. Önbellekte karar değil saatler durduğu için satış tam vaktinde açılır. Kesin kontrol yine transaction içinde yapılır.

4. **Ödeme servisi transaction dışında çağrılır.** Önce ödeme denemesi kaydedilir, sonra servis çağrılır. Böylece yavaş bir servis veritabanı bağlantılarını tutmaz. Yanıt kaybolursa sonuç webhook ya da mutabakat işiyle öğrenilir. Sonuç hangi yoldan gelirse gelsin aynı kod tarafından işlenir.

5. **Tekrarlanan ödeme isteği ikinci kez tahsilat yapmaz.** `Idempotency-Key` başlığı zorunludur. Aynı anahtarla gelen istek mevcut denemenin sonucunu alır. Bir siparişte aynı anda yalnızca bir açık ödeme denemesi olabilir.

6. **Sahipsiz tahsilat iade edilir.** Ödeme; süresi dolmuş, iptal edilmiş ya da zaten ödenmiş bir siparişe gelirse ya da tutarı tutmazsa iade kaydı aynı transaction'da açılır. Başarısız iadeler artan aralıklarla yeniden denenir, sonuç alınamazsa yöneticinin incelemesine bırakılır.

7. **Olaylar veriyle birlikte yazılır.** Olaylar transactional outbox tablosuna kaydedilir ve RabbitMQ'ya oradan aktarılır, bu nedenle RabbitMQ kapalıyken de kaybolmaz. Tüketiciler işledikleri mesajın kimliğini saklar ve tekrar gelen mesajı atlar. Üç yeniden denemede de işlenemeyen mesaj dead-letter kuyruğuna geçer.

8. **Kilit sırası her yerde aynıdır.** Sipariş, ödeme denemesi, iade, rezervasyon, koltuk ve bilet hep bu sırayla kilitlenir. Yine de deadlock ya da kilit zaman aşımı oluşursa işlem yeni bir transaction'da tekrarlanır.

9. **Koltuk haritası hazır JSON olarak önbellekte tutulur.** Harita herkes için aynıdır, bu nedenle her istekte yeniden üretilmez, 1 saniye önbellekte kalır. 5.000 koltuklu harita gzip ile yaklaşık 15 kat küçülür, harita değişmediyse istemci `ETag` sayesinde yalnız `304` alır. Hazır JSON'a geçmek, satış açılışında rezervasyon p95 süresini 4,0 saniyeden 1,5 saniyeye indirmiştir.

10. **Koltuk değişiklikleri istemciye anında iletilir.** Açık haritalar Server-Sent Events ile güncellenir. Her uygulama kopyası, izlenen etkinliğin haritasını saniyede bir önbellekten alıp öncekiyle karşılaştırır ve yalnız farkı gönderir. İzleyici sayısı veritabanı sorgusunu artırmaz. Yavaş bir istemci diğerlerini bekletmez, kaçırdığı turun ardından haritayı yeniden okuması istenir.

11. **Oturum kısa ömürlü token ve dönen çerezle sürer.** Access token 15 dakika geçerlidir. Refresh token 7 günlüktür, `HttpOnly` çerezde taşınır, veritabanında yalnız özeti saklanır ve her yenilemede değişir. Kullanılmış bir refresh token 10 saniyeden sonra yeniden gelirse çalınmış sayılır ve kullanıcının bütün oturumları kapatılır.

12. **Hatalar ProblemDetail biçimindedir.** Yanıtlar RFC 9457 JSON'udur ve `SEAT_UNAVAILABLE` ya da `HOLD_EXPIRED` gibi sabit bir `code` alanı içerir. Tutarlar `long` tipinde kuruş olarak saklanır.

## Yerelde çalıştırma

Yalnızca Docker gerekir.

```bash
cp .env.example .env
docker compose up -d --build --wait
```

| Adres | İçerik |
| --- | --- |
| http://localhost:8080/api/v1/events | API (etkinlik listesi) |
| http://localhost:8080/swagger-ui.html | API belgesi (Swagger UI) |
| http://localhost:8025 | Gönderilen e-postalar (Mailpit) |
| http://localhost:15672 | RabbitMQ yönetim arayüzü |

Yönetici hesabı ilk açılışta `.env` dosyasındaki bilgilerle oluşturulur. `.env.example` içindeki değerler yalnızca yerel kullanım içindir.

API'yi başka bir kökten çağıran bir önyüz için `compose.yaml` içindeki `app` servisine `APP_CORS_ALLOWED_ORIGINS` ortam değişkeni eklenir, örneğin `http://localhost:5173`. Varsayılan ayarda hiçbir kök izinli değildir.

### Örnek: bir bilet satın alma

Komutlar Bash, `curl` ve `jq` gerektirir ve sırayla aynı terminalde çalıştırılır.

Yönetici, iki saat sonra başlayacak on koltuklu bir etkinlik açar:

```bash
source .env
API=http://localhost:8080/api/v1
post() { curl -s -H 'Content-Type: application/json' "$API$1" "${@:2}"; }

ADMIN=$(post /auth/login -d "{\"email\":\"$BOOTSTRAP_ADMIN_EMAIL\",\"password\":\"$BOOTSTRAP_ADMIN_PASSWORD\"}" | jq -r .accessToken)

EVENT=$(jq -n '(now | floor) as $t | {name: "Konser", venueName: "Ana Salon",
  salesOpenAt: ($t - 60 | todate), salesCloseAt: ($t + 3600 | todate), startsAt: ($t + 7200 | todate)}' |
  post /admin/events -H "Authorization: Bearer $ADMIN" -d @- | jq -r .eventId)

jq -n '{seats: [range(1; 11) | {section: "A", row: "1", number: ., priceMinor: 25000}]}' |
  post /admin/events/$EVENT/seats -H "Authorization: Bearer $ADMIN" -d @-
post /admin/events/$EVENT/publish -H "Authorization: Bearer $ADMIN" -X POST
```

Kullanıcı kaydolur, haritadaki ilk iki boş koltuğu ayırır ve öder:

```bash
HESAP='{"email":"ayse@example.com","password":"ornek-parola"}'
post /auth/register -d "$HESAP"
TOKEN=$(post /auth/login -d "$HESAP" | jq -r .accessToken)

SEATS=$(curl -s $API/events/$EVENT/seats | jq -c '[.seats[] | select(.available) | .id][:2]')
HOLD=$(post /events/$EVENT/holds -H "Authorization: Bearer $TOKEN" -d "{\"seatIds\":$SEATS}" | jq -r .holdId)
ORDER=$(post /orders -H "Authorization: Bearer $TOKEN" -d "{\"holdId\":\"$HOLD\"}" | jq -r .orderId)

post /orders/$ORDER/payments -H "Authorization: Bearer $TOKEN" -H 'Idempotency-Key: ornek-odeme-1' -d '{"cardToken":"tok_ok"}'
curl -s -H "Authorization: Bearer $TOKEN" $API/orders/$ORDER/tickets | jq
```

Biletler son komutun çıktısında, e-posta ise http://localhost:8025 adresinde görünür. `tok_ok` yerine başka bir kart token'ı kullanılarak ödeme sorunları denenebilir. Aynı siparişte yeni bir deneme için `Idempotency-Key` değeri de değiştirilmelidir.

| Token | Davranış |
| --- | --- |
| `tok_declined` | Ödeme reddedilir |
| `tok_timeout_ok` | Tutar tahsil edilir, yanıt zamanında dönmez |
| `tok_late_ok` | Tutar 12 dakika sonra tahsil edilir |
| `tok_refund_flaky` | Ödeme başarılı olur, iade ilk denemelerde hata verir |

## API

Tüm API adresleri `/api/v1` ile başlar. OpenAPI şeması [docs/openapi.json](docs/openapi.json) dosyasındadır, bir test bu dosyanın kodla aynı kaldığını denetler. Şema ve Swagger UI varsayılan olarak kapalıdır, Docker Compose ikisini de açar.

| Alan | Adresler | Erişim |
| --- | --- | --- |
| Kimlik | `POST /auth/register`, `POST /auth/login`, `POST /auth/refresh`, `POST /auth/logout` | Herkese açık |
| Etkinlikler | `GET /events`, `GET /events/{id}`, `GET /events/{id}/seats`, `GET /events/{id}/seats/stream` | Herkese açık |
| Rezervasyonlar | `POST /events/{id}/holds`, `GET /holds/{id}`, `DELETE /holds/{id}` | Giriş yapmış kullanıcı |
| Siparişler | `POST /orders`, `GET /orders`, `GET /orders/{id}`, `POST /orders/{id}/cancel`, `GET /orders/{id}/tickets` | Giriş yapmış kullanıcı |
| Ödemeler | `POST /orders/{id}/payments`, `GET /orders/{id}/payments` | Giriş yapmış kullanıcı |
| Webhook | `POST /psp/webhooks` | HMAC imzası |
| Etkinlik yönetimi | `/admin/events` altında oluşturma, güncelleme, listeleme, yayınlama, iptal ve koltuk yükleme | Yönetici |
| İade yönetimi | `GET /admin/refunds`, `POST /admin/refunds/{id}/retry` | Yönetici |
| Kapı kontrolü | `POST /admin/tickets/check-in` | Yönetici |

## Testler

```bash
./mvnw test                   # birim testleri ve modül kuralları, Docker gerekmez
./mvnw verify                 # entegrasyon testleri de çalışır
./mvnw verify -Dgroups=e2e    # iki uygulama kopyasıyla uçtan uca testler
```

Testler için Java 25 gerekir. Entegrasyon testleri, Testcontainers ile açılan gerçek PostgreSQL, Redis ve RabbitMQ üzerinde çalışır.

Eşzamanlılık doğrudan test edilir: aynı koltuğa gelen istekler, kesişen koltuk seçimleri, tam sipariş açılırken dolan rezervasyon süresi, ödeme onaylanırken gelen iptal ve tekrarlanan webhook'lar. Ele alınan 148 durumun tamamı [edge case listesindedir](docs/edge-cases.md). Test adlarının başındaki kimlik bu listeyi gösterir, örneğin `PAY_04a` testi `PAY-04` durumuna aittir.

CI, her push ve pull request'te `./mvnw verify` komutunu çalıştırır. Uçtan uca testler ana dala giden her push'ta ve her gece ayrıca çalışır.

## Yük ve kaos testleri

Ölçümler 26 Aralık 2026'da, 16 çekirdekli ve 64 GB bellekli bulut sunucularında alınmıştır. İki uygulama kopyası, veritabanı ve yükü üreten k6 aynı makinede çalışmıştır.

### Yük testleri

| Senaryo | Yük | Sonuç |
| --- | --- | --- |
| Koltuk yarışı (`yuk05`) | Tek koltuğa aynı anda 1.000 kullanıcı | 1 rezervasyon, 999 `409`, 0 sunucu hatası |
| Satış açılışı (`yuk02`) | 5.000 koltuk, aynı anda 2.000 kullanıcı | Rezervasyon ortancası 67 ms, p95 1.525 ms |
| Koltuk haritası (`yuk04`) | 2 dakika, saniyede 300 okuma | p95 7,5 ms, 36.001 okuma için 235 veritabanı sorgusu |
| Satın alma (`yuk03`) | 6 dakika, saniyede 40 kullanıcıya kadar artan yük | 7.708 ödenmiş sipariş, ödeme p95 1.005 ms |
| Sabit yük (`yuk06`) | 30 dakika, saniyede 15 kullanıcı | 22.708 ödenmiş sipariş, bellek 186 MB'tan 187 MB'a |

Satın alma testlerinde kullanıcıların yaklaşık %16'sı bilerek sorunlu kart kullanır: ödeme geç gelir, yanıt kaybolur ya da tutar yanlış çıkar. Ödenmiş sipariş sayısı bu nedenle kullanıcı sayısından azdır.

İki tasarım kararının ölçülen etkisi:

| Karar | Ölçüm | Önce | Sonra |
| --- | --- | --- | --- |
| Koltuk haritasını hazır JSON olarak saklamak | Satış açılışında rezervasyon p95 | 4.010 ms | 1.525 ms |
| Koltuk haritasını hazır JSON olarak saklamak | Satış açılışında rezervasyon ortancası | 552 ms | 67 ms |
| Redis ön kapısı | Koltuk yarışında veritabanı transaction sayısı | 3.802 | 2.709 |

Satış açılışı değerleri üç koşunun ortancasıdır. Yeni sürümde p95 koşudan koşuya 807 ms ile 2.774 ms arasında değişmiştir. Transaction sayıları üç koşunun ortalamasıdır. Ön kapı veritabanının yükünü azaltır, yanıt süresini kısaltmaz. Diğer testlerin sonuçları tek koşudan alınmıştır.

### Kaos testleri

Satış sürerken bir bileşen bozulur. Her senaryo tam ölçekte bir kez koşulmuştur.

| Senaryo | Arıza | Sonuç |
| --- | --- | --- |
| `kaos01` | Uygulama kopyaları sırayla öldürüldü | Bağlantısı kopan 4.199 istek yinelendi, aynı ödeme için ikinci bir deneme oluşmadı |
| `kaos02` | Redis durduruldu, sonra donduruldu | Satış sürdü, donma sırasında rezervasyon p95 12 ms'den 206 ms'ye çıktı |
| `kaos03` | RabbitMQ 2 dakika durduruldu | Outbox'ta biriken 2.399 olay 7 saniyede yayınlandı |
| `kaos04` | Ödeme servisi 3 dakika donduruldu | Geç gelen 158 tahsilat iade edildi, iadelerden biri yönetici ucundan yeniden başlatıldı |
| `kaos05` | PostgreSQL yeniden başlatıldı, sonra öldürüldü | Veritabanı açıldıktan en geç 1 saniye sonra iki kopya da yeni kullanıcı kaydı kabul etti, kesinti sırasında 19 istek `503` aldı |
| `kaos06` | Kopyaların saatleri 3 saniye farklıydı | Süre sınırındaki 1.025 istek `HOLD_EXPIRED` aldı, çift satış olmadı |
| `kaos07` | Uygulama kopyaları sırayla yeniden başlatıldı | Kopyalar 1-2 saniyede kapandı, yarım kalan istek olmadı |
| `kaos08` | 5.000 siparişli etkinlik iptal edilirken uygulama öldürüldü | İptal kaldığı yerden sürdü, son iade 27 saniyede tamamlandı |
| `kaos09` | E-posta sunucusu 1 dakika durduruldu | Dead-letter kuyruğuna düşen 92 mesaj geri taşındı ve işlendi |

Her senaryonun sonunda 14 SQL kuralı veriyi denetler: çift satılmış koltuk, karşılıksız tahsilat, takılı kalmış sipariş ve kayıp iade aranır. Ödenmiş siparişlerin toplamı ödeme servisindeki bakiyeyle de karşılaştırılır. Hiçbir senaryoda ihlal bulunmamıştır.

### Ölçüm koşulları

- Kaos, satın alma ve sabit yük testlerinde süreler kısaltılmıştır. Örneğin rezervasyon 10 dakika yerine 20 saniye geçerlidir.
- Koltuk yarışında bütün istekler tek kopyaya gönderilir, diğer testlerde yük iki kopyaya dağılır.
- Sabit yük testinin ilk koşusu test betiğindeki bir hata yüzünden başarısız olmuştur. Tablodaki sonuç, düzeltmeden sonraki koşuya aittir.
- İstek sınırı `kaos02` dışındaki senaryolarda kapalıdır.
- Satış ön kontrolü, canlı koltuk durumu ve Redis yokken uygulanan yerel istek sınırı ölçümlerden sonra eklenmiştir, tablolardaki sayılara etkileri ölçülmemiştir.
- Satış açılışı dışındaki testler, koltuk haritası hazır JSON'a geçirilmeden önceki sürümle koşulmuştur.

### Çalıştırma

```bash
load/kos.sh kucuk yuk02    # küçük ölçekli deneme
load/kos.sh tam kaos05     # tam ölçekli test, güçlü bir makine gerektirir
```

Betikler `load/` ve `chaos/` klasörlerindedir. Docker, Bash, `jq`, `curl` ve k6 gerektirir.

## Bilinen sınırlar

- Satış açılışında rezervasyon p95 süresi 1,5 saniyedir, 500 ms hedefinin üzerindedir.
- Access token iptal edilemez. Çıkıştan ya da oturum iptalinden sonra en çok 15 dakika daha geçerli kalır.
- Redis erişilemez olduğunda istek sınırı her kopyada ayrı sayılır, bu yüzden toplam sınır kopya sayısı kadar gevşer.
- E-posta en az bir kez teslim edilir. Uygulama gönderimden hemen sonra kapanırsa aynı e-posta ikinci kez gidebilir. Kaybolan bir bilet yerine tekrarlanan bir e-posta bilinçli olarak tercih edilmiştir.
- Kısmi iade ve koltuk değişikliği kapsam dışıdır.

## Kullanılan teknolojiler

Java 25, Spring Boot 4.2, Spring Security (JWT), Spring Data JPA, JdbcClient, PostgreSQL 18, Flyway, Redis 8, Caffeine, RabbitMQ 4.4, springdoc-openapi, ArchUnit, Testcontainers, k6, Docker Compose, GitHub Actions.

## Lisans

[MIT](LICENSE)
