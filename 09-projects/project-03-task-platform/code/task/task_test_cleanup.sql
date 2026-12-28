-- 项目三任务调度平台：**仅测试专用库**（库名以 `_test` 结尾）显式清理脚本。
-- 生产库严禁执行本文件；应用侧由 MysqlTaskScheduler.resetDataIfTestDb() 做库名保护后执行。
-- 清理前必须显式确认：SELECT DATABASE(); 输出的库名必须以 _test 结尾。
-- 注意：自动化测试进程不应依赖本脚本做启动清理（多进程共享测试库会互相清空），只按自身前缀定向删除。

DELETE FROM task_audit;
DELETE FROM task_spec;