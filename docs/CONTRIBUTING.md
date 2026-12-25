# Katkıda Bulunma Rehberi (`CONTRIBUTING.md`)

1. `main` dalına doğrudan push yerine özellik/düzeltme dalları (`feat/...`, `fix/...`, `security/...`) üzerinden Pull Request açın.
2. Mevcut Flyway migrasyon dosyalarını (`V1__...`, `V2__...`) asla değiştirmeyin; yeni şema değişikliklerini artan sürüm numarasıyla (`V3__...`) ekleyin.
3. İş kurallarını controller'a değil servis/domain katmanına yazın; her yeni endpoint için yetkilendirme ve sahiplik/organizasyon testleri ekleyin.
4. Parola, JWT, gizli anahtar veya gereksiz kişisel verileri koda, testlere veya loglara yazmayın (Gitleaks CI'da otomatik kontrol eder).
5. PR açmadan önce `mvn -B test -f backend/pom.xml`, `cd frontend && npm test && npm run build` ve `docker compose config -q` komutlarını doğrulayın.
