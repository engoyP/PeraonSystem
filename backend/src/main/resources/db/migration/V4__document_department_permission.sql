INSERT INTO role_permission (role_id, permission)
SELECT id, 'docs.read.all-departments' FROM access_role WHERE code = 'quality'
    AND EXISTS (SELECT 1 FROM role_permission WHERE role_id = access_role.id AND permission = 'docs.read');
