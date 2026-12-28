# 平台工程开发规范

## 开发入口与目录边界

从[文档首页](docs/README.md)按使用场景查找说明，从[开发手册](docs/development/README.md)按模块定位实现。变更一项能力时同步更新实现、用户手册、回归用例和发行清单。

| 目录 | 归属和约束 |
| --- | --- |
| [server](server/README.md) | 认证、权限、配置、任务调度、验收与发布状态的权威来源 |
| [web](web/README.md) | 页面、交互、请求和前端类型。禁止借前端隐藏操作替代后端权限校验 |
| [worker](worker/README.md) | 按能力划分运行模块。入口保持稳定，测试独立放在 tests |
| [deploy](deploy/README.md) | 对外只维护 deploy/deploy.sh。按目标系统分目录，共用实现放 common，运维工具和测试分开 |
| [docs](docs/README.md) | 按任务归档。新说明必须从对应分区可达，废弃方案移入 archive 并标明适用范围 |
| [examples](examples/README.md) | 可复制的独立样例。禁止在平台根目录放置会被上游探测自动执行的示例配方 |
| tools | 仓库级验证工具。部署不携带检查脚本、开发依赖和测试数据 |

使用 `bash tools/check.sh` 执行常规检查，可指定 `docs`、`web`、`server`、`worker`、`deploy` 缩小本地检查范围。首次先在 web 中执行 `npm ci`。涉及数据库、容器、浏览器、真实设备时单独报告集成验证与跳过项。改动部署、运行协议或实例池时，验证升级、失败回滚、旧配置兼容和在途任务保护。

整理项目时，先核对运行清单、构建资源、引用和回滚依赖，再清退无引用文件。保留能复现真实错误的最小样本和回归测试。禁止清理用户数据、未提交工作、发布产物或现场证据来消除测试失败。

## Java 后端开发规范

- JDK 21、Maven，按业务模块组织，模块内区分 controller、service、service/impl、mapper、vo、dto、entity。
- Controller 放在对应业务模块的 controller 包，按职责划分。共用路由前缀提取为类级 @RequestMapping，公开接口方法以中文 Javadoc 说明用途。
- Controller 只处理 HTTP、参数校验和响应映射；业务逻辑属于 Service，普通 CRUD 使用 MyBatis-Plus BaseMapper 与 IService/ServiceImpl；每个 Mapper 接口必须在 resources/mapper 下有同名 XML，namespace 使用接口全限定名。自定义 SQL 统一写在 XML 中，禁止在接口使用 SQL 注解。仅继承 BaseMapper 时保留对应 XML，基础 CRUD 由框架生成。
- 禁止 Map<String,Object> 作为公共接口契约，Controller 对外响应使用 VO，Service 内部传递使用 DTO，Mapper 使用持久层 DO。
- 平台 Controller 的 JSON 响应统一使用 `Result<T>`，包含字符串 `code`、`msg`、`errorCode` 和泛型 `data`。通过 `ResultUtils` 创建响应，成功码为 `"0"`，失败码为 `"1"`，无数据操作使用 `Result<Void>`。异常响应保留对应的 HTTP 状态码，文件下载和外部协议按各自的响应格式返回。
- Spring 组件依赖使用 @Resource 字段注入，配置项通过字段或专用配置对象注入，组件依赖不使用构造器注入。业务 Service 提供接口和 service/impl 实现类，下载响应组装、统一异常处理等通用 HTTP 组件放在 common/component。
- 公共业务类、接口及对外方法显式 public；Java 四空格缩进，参照 biz-chat-server 的中文 Javadoc、Lombok 和数据服务分层。
- Java 类型使用显式 import，避免通配符和在方法体中书写全限定类名。
- Java 局部变量和 try-with-resources 资源均使用显式类型声明，禁止使用 `var`。此规则也适用于测试代码。
- 类和方法使用常规多行格式，禁止为了缩短文件压缩代码。方法或构造器的参数声明需要换行时，首个参数紧跟左括号，后续参数各占一行，续行缩进 8 个空格并以逗号开头，右括号跟在最后一个参数后。方法声明、方法调用、构造调用、注解和条件表达式中，左括号与首个参数或条件同一行，右括号跟在最后一个参数或条件之后。换行时只在参数或条件之间断行，避免在左括号之后或右括号之前断行。Java 格式化及检查使用 `web/` 的 `npm run format` 和 `npm run format:check`。
- SQLite 表结构统一在 `server/src/main/resources/db/schema.sql` 声明，禁止 Service 构造函数创建表。
- Controller 异常由 common/component 中的 GlobalExceptionHandler 统一转为 Result。各模块业务异常继承 ServiceException，统一由该处理器映射为 Result。保留 Spring MVC 的 HTTP 状态和响应头，未知异常统一返回 HTTP 500，日志不包含凭证和原始敏感输入。
- 各模块在自身 exception 包定义 `*ErrorCode` 枚举并实现 `ServiceCode`，同时定义继承 `ServiceException` 的模块异常。模块异常构造器接收对应模块的错误码枚举，可附带原始异常。业务代码抛出模块异常。公共包仅保存基础类型、统一处理器及通用 HTTP 错误码。业务错误码为七位数字字符串，前三位标识模块，后四位为模块内序号。通用 HTTP 错误使用状态码字符串。启动配置错误也使用所属模块异常，底层校验可以使用专项异常。框架及 I/O 异常在需要转换时保留原始 cause。
- 类、接口、构造器和对外方法使用多行中文 Javadoc，参照 AbstractPermissionMapperProcessor。类说明职责与必要的约束，方法说明行为，有参数、返回值或异常契约时使用相应的 @param、@return、@throws 标签，并在描述与标签之间留一个空行。实现类继承接口契约，补充实现独有的行为。
- 关键行为必须验证，不能将未执行检查记为通过。

## 账号和 AI 配置

- 登录与登出路由由 auth 模块的 Controller 声明并返回统一 Result，Spring Security 负责凭证验证、会话安全上下文与权限控制。

- 用户使用统一注册入口，空库首个注册账号经初始化令牌验证后获得管理员角色，后续注册账号获得普通用户角色。角色组和菜单权限预留扩展，后续由角色加入角色组，角色组关联系统及菜单授权。
- 可编辑的账号及 AI 服务配置存入数据库。账号密码保存哈希，AI API Key 加密保存，密钥不出现在接口响应或日志中。管理台提供 AI 服务配置与连通性检查。

## Vue

- Vue 3 单文件组件、TypeScript、script setup。
- 页面、组件、API、类型、组合式函数分开，不在 main 中写页面和网络逻辑。
- 事件处理使用命名函数，避免把业务流程写进模板。
- 统一格式化和静态检查；用户可见错误与加载状态必须完整。

## 交付

- 不提交 IDE 文件、真实密钥、数据库、产物、依赖目录。
- 不以演示代码替代完整功能；未完成的能力在实施记录明确标注。
- 保留旧 PHP 站，迁移验收后再删除，禁止未经验证切换生产。

## 平台通用性与项目配置边界

- 平台运行代码、发行脚本和目录结构必须按能力或协议划分。禁止按套件名、套件 ID、仓库 URL、组织、分支、版本前缀或特定项目的文件名分支，也禁止为某个项目新增平台专属模块、脚本、路由或默认值。将同样的判断换成别名、摘要或隐藏在通用名称下仍属违规。
- 版本来源、镜像、工具链、目录、启动参数、数据库、迁移账本、服务配置、业务 API、样本与预期结果等项目差异，交给流水线节点、受审脚本或可信声明配置。常见协议可有独立实现，按声明选择。平台不得根据申请验收的制品或上游仓库动态导入验收代码。
- 新接入项目应能复用已有配置、模板和节点。确需支持新协议时，先定义可复用的输入、输出、校验和失败行为，再实现能力。不能识别或缺少必要配置时须给出原因，不允许静默跳过验收、伪造通过或放宽已有发布条件。
- 每次修改均检查前端、后端、Worker、部署与升级回滚。套件标识只能作为独立配置、文档示例、测试数据或用户数据出现。检查实际业务语义，不能仅凭关键字扫描判断通用性。
- 同一能力至少用两个不同标识的项目验证，其中一个使用不同路径或参数的合成样本。覆盖历史配置、无匹配项、无效配置和失败路径。运行 `python3 -B -m unittest discover -s worker` 与 `python3 -B -m unittest discover -s deploy -p 'test_worker*.py'`，变更发行布局时另做两种发行包校验。两种发行包暂存前自动运行 `deploy/tests/test_worker_generic.py`，禁止通过改名或跳过检查放行项目特例。新运行文件必须进入 `worker/runtime.list`，不允许打包测试或开发目录。
