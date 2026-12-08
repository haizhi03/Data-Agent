# MySQL 后台管理系统测试库

已在本地 `localhost:3306` 创建独立的 `sys_demo` 数据库。使用现有 `localhost@3306` 连接，刷新数据库列表后即可访问。该库用于测试后台管理业务数据和 ER 图。

共 **10 张表、14 条物理外键、150 行虚构数据**，均使用 InnoDB 与 utf8mb4。

| 表 | 用途 | 行数 |
| --- | --- | --- |
| `sys_department` | 部门树 | 6 |
| `sys_user` | 用户及直属主管 | 12 |
| `sys_user_profile` | 用户档案，一对一，含 JSON 偏好 | 12 |
| `sys_role` | 角色与部门数据范围 | 5 |
| `sys_menu` | 菜单树 | 12 |
| `sys_permission` | 菜单操作权限 | 18 |
| `sys_user_role` | 用户与角色多对多 | 16 |
| `sys_role_permission` | 角色与权限多对多 | 49 |
| `sys_dict_type` | 字典类型 | 4 |
| `sys_dict_item` | 字典项 | 16 |

已实际导入并验证各表行数、外键元数据及权限联查。使用项目当前编译的 `ErDiagramGraph` 组装后，可识别 **16 条关系：1 条一对一、13 条一对多、2 条多对多**。图关系包含从关联表推导的多对多，因此比物理外键多两条。未进行浏览器视觉验收。

查看方式：刷新连接 → 展开 `sys_demo` → 右键“表”→“ER 图”→“显示全部连线”。也可勾选“折叠关联表”查看多对多关系。

数据含停用用户、历史部门、隐藏菜单、多个角色、空邮箱/手机号/登录时间、中文和 JSON，适合测试查询、筛选、分页、编辑及约束。用户记录仅为业务测试数据，未接入应用登录。

完整脚本：[mysql-system-demo.sql](mysql-system-demo.sql)。当前实例已经导入，无需重复执行。另一个实例需为 MySQL 8.0.16+，且不存在 `sys_demo` 数据库；按顺序执行完整脚本即可。DDL 会隐式提交，脚本不包含清理或覆盖已有数据库的操作。

```sql
-- 用户所属部门和角色
SELECT U.id, U.username, U.nickname, D.name AS department_name,
       GROUP_CONCAT(R.name ORDER BY R.id SEPARATOR '、') AS role_names
FROM sys_demo.sys_user U
JOIN sys_demo.sys_department D ON D.id = U.department_id
LEFT JOIN sys_demo.sys_user_role UR ON UR.user_id = U.id
LEFT JOIN sys_demo.sys_role R ON R.id = UR.role_id
GROUP BY U.id, U.username, U.nickname, D.name
ORDER BY U.id;

-- JSON 字段查询
SELECT U.username, P.preferences->>'$.theme' AS theme
FROM sys_demo.sys_user U
JOIN sys_demo.sys_user_profile P ON P.user_id = U.id;
```
