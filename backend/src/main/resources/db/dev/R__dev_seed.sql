-- DEV ONLY demo data (loaded only with the "dev" profile).
-- Sign in with any address @demo.edu: the one-time code is printed in the app log.

INSERT INTO tenants (id, slug, name)
VALUES ('11111111-1111-1111-1111-111111111111', 'demo-campus', 'Demo Campus')
ON CONFLICT (id) DO NOTHING;

INSERT INTO tenant_domains (domain, tenant_id)
VALUES ('demo.edu', '11111111-1111-1111-1111-111111111111')
ON CONFLICT (domain) DO NOTHING;

INSERT INTO users (id, tenant_id, email, display_name)
VALUES
    ('aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa', '11111111-1111-1111-1111-111111111111', 'asha@demo.edu', 'Asha'),
    ('bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb', '11111111-1111-1111-1111-111111111111', 'ravi@demo.edu', 'Ravi')
ON CONFLICT (id) DO NOTHING;
