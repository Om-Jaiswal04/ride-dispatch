-- Phase 4: operations staff accounts (provisioned, never self-signup; see Role.OPERATOR).
ALTER TABLE users DROP CONSTRAINT users_role_check;
ALTER TABLE users ADD CONSTRAINT ck_users_role CHECK (role IN ('RIDER', 'DRIVER', 'OPERATOR'));
