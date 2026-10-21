-- Fail on conflicting legacy data; never silently demote accounts.
CREATE UNIQUE INDEX uq_single_system_admin ON account(system_role) WHERE system_role = 'ADMIN';
