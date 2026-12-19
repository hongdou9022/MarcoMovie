CREATE UNIQUE INDEX users_single_admin ON users(role) WHERE role='admin';
CREATE TRIGGER users_admin_immutable_role BEFORE UPDATE OF role ON users WHEN OLD.role <> NEW.role BEGIN SELECT RAISE(ABORT, 'role_immutable'); END;
CREATE TRIGGER users_admin_immutable_enabled BEFORE UPDATE OF enabled ON users WHEN OLD.role='admin' AND OLD.enabled <> NEW.enabled BEGIN SELECT RAISE(ABORT, 'admin_immutable'); END;
CREATE TRIGGER users_admin_immutable_delete BEFORE DELETE ON users WHEN OLD.role='admin' BEGIN SELECT RAISE(ABORT, 'admin_immutable'); END;
