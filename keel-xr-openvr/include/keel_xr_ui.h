/*
 * keel-xr 通用 UI 渲染 C ABI：接收 Kotlin 侧生成的 DisplayList 二进制（KXDL），
 * 在 D3D11 + Direct2D + DirectWrite 上执行，并以多窗口 Overlay 宿主提交到 OpenVR。
 *
 * 约定：OpenVR 会话由 keel_xr_session_start 先行建立；本模块不重复初始化 OpenVR。
 * 每个窗口 = 独立 Overlay 贴图 + 位姿 + 输入状态；窗口顺序即绘制/拾取顺序。
 * 线程：除 poll/measure 外均可从任意线程调用，渲染与事件泵在引擎线程。
 */
#ifndef KEEL_XR_UI_H
#define KEEL_XR_UI_H

#include <stdint.h>

#if defined(_WIN32)
#  if defined(KEEL_XR_OPENVR_BUILD)
#    define KEEL_XR_UI_API __declspec(dllexport)
#  else
#    define KEEL_XR_UI_API __declspec(dllimport)
#  endif
#else
#  define KEEL_XR_UI_API
#endif

#ifdef __cplusplus
extern "C" {
#endif

#define KEEL_XR_UI_ABI_VERSION 5

/* 指针身份：同一表面可同时存在多个独立指针（左右手激光同时戳键盘等）。 */
#define KEEL_XR_POINTER_DEFAULT 0
#define KEEL_XR_POINTER_LEFT 1
#define KEEL_XR_POINTER_RIGHT 2

#define KEEL_XR_UI_EVENT_POINTER_MOVE 1
#define KEEL_XR_UI_EVENT_POINTER_DOWN 2
#define KEEL_XR_UI_EVENT_POINTER_UP 3
#define KEEL_XR_UI_EVENT_WHEEL 4
#define KEEL_XR_UI_EVENT_KEY_CHAR 5
#define KEEL_XR_UI_EVENT_KEY_BACKSPACE 6
#define KEEL_XR_UI_EVENT_KEY_ENTER 7
#define KEEL_XR_UI_EVENT_KEY_CLOSE 8
/* 引擎测得的窗口 LOD 张角/档位提示（key 为窗口 key；measure 接口为主，事件用于观测） */
#define KEEL_XR_UI_EVENT_LOD 9
/* 进入/退出操作模式请求（mock /operate 注入；key 为空，codepoint 0=toggle/1=enter/2=exit） */
#define KEEL_XR_UI_EVENT_OPERATE 10
/* 轮盘键按住/松开（左 X / mock R/Alt；codepoint 0=按下展开，1=松开触发或取消） */
#define KEEL_XR_UI_EVENT_WHEEL_KEY 11
/* 轮盘内确认键 / 操作模式内退出（X 键；mock /wheel confirm 注入） */
#define KEEL_XR_UI_EVENT_WHEEL_X 12
/* 轮盘取消（无选中收起；mock /wheel cancel 注入） */
#define KEEL_XR_UI_EVENT_WHEEL_CANCEL 13
/* 按方向扇区直接选择（mock /wheel select 注入；codepoint 为 WheelSector 序号 0=RIGHT…7=UP_RIGHT） */
#define KEEL_XR_UI_EVENT_WHEEL_SELECT 14
/* 坐标轴握持修饰键（按住临时关闭吸附；codepoint 0=按下，1=松开；mock /input/digital keelxr/in/Modifier） */
#define KEEL_XR_UI_EVENT_GIZMO_MODIFIER 15
/* Esc 键（设置对话框关闭；mock /key {"type":"esc"} 注入） */
#define KEEL_XR_UI_EVENT_KEY_ESC 16
/* 圆柱面拖拽位姿（移动窗口捕获期间由引擎直接求解并应用；x=方位角(度)，y=半径(米)，wheel=高度(米)） */
#define KEEL_XR_UI_EVENT_DRAG_POSE 17
/* 临时诊断：拖拽期间携带摇杆原始读数（key 存格式化调试文本） */
#define KEEL_XR_UI_EVENT_STICK_DEBUG 18

typedef struct keel_xr_window_config {
    uint32_t abi_version;
    uint32_t surface_width_dp;  /* 整张窗口表面 dp 宽（卡片 + 右侧 DPI 列） */
    uint32_t surface_height_dp; /* 整张窗口表面 dp 高（卡片 + 底部操作条） */
    uint32_t card_width_dp;     /* 云母卡片逻辑宽（dp）；用于物理宽度与 LOD 张角 */
    uint32_t card_height_dp;
    float width_meters_at_dpi1; /* 卡片物理宽度（米）；DPI 只改界面密度，不缩放物理尺寸 */
    float dpi;                  /* 逻辑→纹理/物理缩放，0 视为 1.0 */
    uint32_t stereo;            /* 1 = 双目 SBS 平行渲染（纹理宽为单眼两倍） */
    uint32_t world_anchor;      /* 1 = 世界固定（按极坐标）；0 = 跟随头显 */
    float anchor_distance_meters;
    float anchor_lateral_meters;
    float anchor_height_meters;
    uint32_t auto_show;         /* 1 = 创建后显示 */
    char key[128];
    char title[128];
} keel_xr_window_config;

typedef struct keel_xr_window_event {
    uint32_t type;
    char key[128];   /* 窗口 key；窗口外空白点击/操作模式请求时为空 */
    float x;         /* 0..1 归一化（相对窗口表面左上原点）；-1 表示窗口外 */
    float y;
    int32_t button;  /* 0 左键 / 1 右键 / 2 中键 */
    /* 指针身份（KEEL_XR_POINTER_*）：多指针按下/移动/抬起按此隔离状态，同一表面可多点同时操作 */
    int32_t pointer;
    float wheel;     /* 滚轮增量，正数向下滚动 */
    uint32_t codepoint;
} keel_xr_window_event;

KEEL_XR_UI_API int32_t keel_xr_ui_start(void);
KEEL_XR_UI_API int32_t keel_xr_ui_stop(void);
KEEL_XR_UI_API int32_t keel_xr_ui_is_running(void);
KEEL_XR_UI_API const char* keel_xr_ui_last_error(void);

/* 注册窗口（重复 key 会替换旧窗口）；几何/LOD/位姿/可见性通过下方接口增量更新。 */
KEEL_XR_UI_API int32_t keel_xr_window_register(const keel_xr_window_config* config);
KEEL_XR_UI_API int32_t keel_xr_window_unregister(const char* key);
/* 提交一帧 DisplayList 二进制（KXDL）；revision 用于去重。 */
KEEL_XR_UI_API int32_t keel_xr_window_submit(const char* key, const uint8_t* data, uint32_t length,
                                             uint32_t revision);
/* 更新逻辑尺寸与 DPI（缩放按钮 / DPI 滑条 / 设置）；会按需重建纹理与 Overlay 物理宽度。 */
KEEL_XR_UI_API int32_t keel_xr_window_set_geometry(const char* key, uint32_t surface_width_dp,
                                                   uint32_t surface_height_dp, uint32_t card_width_dp,
                                                   uint32_t card_height_dp, float dpi, float width_meters_at_dpi1);
/* 设置自动分辨率分档倍率（由 Kotlin WindowLodEvaluator 决策后下发）。 */
KEEL_XR_UI_API int32_t keel_xr_window_set_lod(const char* key, float scale);
/* 世界固定模式下的极坐标位姿（方位角/半径/离地高度），窗口始终正对用户。 */
KEEL_XR_UI_API int32_t keel_xr_window_set_polar_pose(const char* key, float azimuth_deg, float radius_m,
                                                     float height_m);
/* 放置模式：follow_head=1 跟随头显（距离米）；0 锁定世界坐标（恢复极坐标位姿）。 */
KEEL_XR_UI_API int32_t keel_xr_window_set_placement(const char* key, uint32_t follow_head, float distance_m);
KEEL_XR_UI_API int32_t keel_xr_window_set_visible(const char* key, int32_t visible);
/* 显示/隐藏指定窗口对应的系统虚拟键盘；键盘事件经 keel_xr_ui_poll_event 返回并带窗口 key。 */
KEEL_XR_UI_API int32_t keel_xr_window_show_keyboard(const char* key, int32_t show);
/* 设置窗口 Overlay 不透明度（0.3~1.0，与设置对话框“不透明度”字段一致）。 */
KEEL_XR_UI_API int32_t keel_xr_window_set_opacity(const char* key, float opacity);
/* 读取引擎最近测得窗口对眼睛距离（米）与张角（度）；返回 0 表示有效。 */
KEEL_XR_UI_API int32_t keel_xr_window_measure(const char* key, float* out_distance_m, float* out_angular_deg);
/* 把指定窗口当前纹理导出为 32 位 BMP（用于 mock/无头验证）。 */
KEEL_XR_UI_API int32_t keel_xr_window_save_frame_bmp(const char* key, const char* path_utf8);
KEEL_XR_UI_API int32_t keel_xr_ui_poll_event(keel_xr_window_event* out);

/*
 * 轮盘展开/收起时通知引擎：按手把轮盘/确认 action set 的优先级提到 Overlay 全局最大
 * （沿用 action_priority 的按手受限策略，避免被游戏同按键绑定抢走，也不长期占用）。
 * hand: -1 双手 / 0 左手 / 1 右手。
 */
KEEL_XR_UI_API int32_t keel_xr_ui_set_wheel_active(int32_t active, int32_t hand);

/*
 * 切入/退出操作模式：切换所有窗口 Overlay 的 SteamVR 激光鼠标交互。
 * active != 0 时为可交互窗口启用 VROverlayInputMethod_Mouse + MakeOverlaysInteractiveIfVisible（系统激光生效）；
 * 退出时关闭该标志并置 None，窗口回到只读冻结态。轮盘 Overlay 始终不参与系统激光。
 */
KEEL_XR_UI_API int32_t keel_xr_ui_set_operate(int32_t active);

/*
 * 系统级 3D Surface（设计文档 §6.6.1）：独立 billboard Overlay，默认默认关闭（AUTO）：
 * 只有注册了 Scene3dSurface（坐标轴开启/插件声明 3D 物体）才创建 Overlay 与渲染。
 * 坐标轴 Gizmo 是系统内置实例；后续 D3D 物体共用同一生命周期与接口。
 */
#define KEEL_XR_SCENE3D_ABI_VERSION 1
#define KEEL_XR_SCENE3D_BILLBOARD_EYE 0
#define KEEL_XR_SCENE3D_BILLBOARD_YAW 1
#define KEEL_XR_SCENE3D_BILLBOARD_FIXED 2
#define KEEL_XR_SCENE3D_MODE_AUTO 0
#define KEEL_XR_SCENE3D_MODE_NEVER 1
#define KEEL_XR_SCENE3D_MODE_ALWAYS 2

typedef struct keel_xr_scene3d_config {
    uint32_t abi_version;
    uint32_t surface_width_dp;
    uint32_t surface_height_dp;
    float width_meters;
    uint32_t billboard;            /* EYE / YAW / FIXED */
    float anchor_x;                /* 世界锚点（anchor_window 为空时生效） */
    float anchor_y;
    float anchor_z;
    char anchor_window[128];       /* 非空时锚定该窗口中心（世界固定窗口） */
    float anchor_offset_meters;    /* 沿视线朝眼睛前移的偏移（米） */
    uint32_t receives_pointer;     /* 1 = 控制器射线可拾取并回发指针事件 */
    uint32_t stereo;               /* 1 = 双目 SBS */
    uint32_t visible;              /* 1 = 注册后立即显示 */
    char key[128];
    char title[128];
} keel_xr_scene3d_config;

/* 注册/替换一个 3D Surface；NEVER 模式下忽略注册（不创建 Overlay）。 */
KEEL_XR_UI_API int32_t keel_xr_scene3d_register(const keel_xr_scene3d_config* config);
KEEL_XR_UI_API int32_t keel_xr_scene3d_unregister(const char* key);
KEEL_XR_UI_API int32_t keel_xr_scene3d_submit(const char* key, const uint8_t* data, uint32_t length,
                                              uint32_t revision);
/* 更新锚点/朝向策略（billboard 同上；offset 沿视线朝眼睛前移）。 */
KEEL_XR_UI_API int32_t keel_xr_scene3d_set_anchor(const char* key, uint32_t billboard, float anchor_x,
                                                  float anchor_y, float anchor_z, const char* anchor_window,
                                                  float offset_meters);
KEEL_XR_UI_API int32_t keel_xr_scene3d_set_visible(const char* key, int32_t visible);
/* 系统策略：AUTO（默认）/ NEVER / ALWAYS。 */
KEEL_XR_UI_API int32_t keel_xr_scene3d_set_mode(int32_t mode);

/* 窗口局部旋转偏移（度，坐标轴 Gizmo 拖拽旋转环后提交；作用于朝向用户的基础姿态之上）。 */
KEEL_XR_UI_API int32_t keel_xr_window_set_rotation(const char* key, float yaw_deg, float pitch_deg,
                                                   float roll_deg);

/*
 * 边框拖拽（移动/缩放/DPI）指针捕获：active=1 时冻结该窗口当前面板位姿与尺寸，
 * 拖动期间用控制器射线与冻结平面求交生成稳定的归一化指针坐标（可越出 0..1），
 * 避免窗口移动/缩放后 SteamVR 相对坐标反馈发散；active=0 结束捕获。
 */
#define KEEL_XR_UI_CAPTURE_MODE_PLANE 0
#define KEEL_XR_UI_CAPTURE_MODE_CYLINDER 1
KEEL_XR_UI_API int32_t keel_xr_window_set_pointer_capture(const char* key, int32_t active);
/*
 * 带模式的指针捕获：mode=CYLINDER 用于移动窗口——以当前头显为圆柱轴心、窗口半径为圆柱半径，
 * 控制器射线与圆柱面求交直接驱动极坐标位姿（面向用户、支持右摇杆调半径），
 * 期间经 KEEL_XR_UI_EVENT_DRAG_POSE 回传最新方位角/半径/高度；PLANE 与旧接口等价。
 */
KEEL_XR_UI_API int32_t keel_xr_window_set_pointer_capture_ex(const char* key, int32_t active, int32_t mode);

#ifdef __cplusplus
}
#endif

#endif /* KEEL_XR_UI_H */
