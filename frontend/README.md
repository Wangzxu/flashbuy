# 瞬购前端

`templates/` 和 `static/` 完整复制自原项目 `miaosha-v1/src/main/resources/` 下的同名目录，保留原始页面、脚本、图片和第三方资源，没有改写页面业务。

- `templates/`：Thymeleaf 模板，由后端渲染，不能直接双击 HTML 来验证页面。
- `static/`：CSS、JavaScript、图片、字体和静态详情页。
- 前端没有 npm 构建步骤，不需要新建 Vue 或 React 工程。
- 后端 Maven 构建会将这两个目录复制到 classpath；修改前端后，重新执行构建或 `mvn spring-boot:run` 以同步资源。
- 登录预览入口：`http://localhost:8081/login/to_login`。

目前只提供页面预览；登录、商品、秒杀、订单和消息接口需要逐步实现。依赖用户、商品数据的模板不能在没有相应后端模型时完整渲染。页面保留了原来的 MD5、接口路径和响应字段，仅用于后续对照学习，不代表已完成接口适配。

