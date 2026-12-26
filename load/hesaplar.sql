INSERT INTO app_user (id, email, password_hash)
SELECT ('00000000-0000-4000-8000-' || lpad(to_hex(no), 12, '0'))::uuid, 'hesap-' || no || '@test.local', 'giris-kapali'
FROM generate_series(1, :adet) AS no;
