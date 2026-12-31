//go:build cgo

#import <Cocoa/Cocoa.h>
#import <UserNotifications/UserNotifications.h>
#import <WebKit/WebKit.h>
#include "_cgo_export.h"
#include "window_darwin.h"

static NSString *L(NSString *zh, NSString *en) { return goZh() ? zh : en; }
static NSString *S(const char *s) { return [NSString stringWithUTF8String:s] ?: @""; }
static void onMain(void (^work)(void)) {
	if (NSThread.isMainThread) work(); else dispatch_async(dispatch_get_main_queue(), work);
}

// 网页铺满整个窗口，会把标题栏的鼠标操作接走，所以上面盖一条透明的，专门用来拖窗口。
@interface Grip : NSView
@property (weak) NSView *below;
@end

@implementation Grip
- (BOOL)acceptsFirstMouse:(NSEvent *)e { return YES; }
- (BOOL)mouseDownCanMoveWindow { return NO; } // 透明的默认是 YES，那样 mouseDown 收不到
- (void)mouseDown:(NSEvent *)e {
	if (e.clickCount != 2) return [self.window performWindowDragWithEvent:e];
	// 双击照系统设置里选的来。
	NSString *want = [NSUserDefaults.standardUserDefaults stringForKey:@"AppleActionOnDoubleClick"];
	if ([want isEqual:@"None"]) return;
	if ([want isEqual:@"Minimize"]) [self.window performMiniaturize:nil]; else [self.window performZoom:nil];
}
- (void)scrollWheel:(NSEvent *)e { [self.below scrollWheel:e]; }
@end

@interface Flow : NSObject <NSApplicationDelegate, NSWindowDelegate, NSMenuDelegate, WKNavigationDelegate, WKUIDelegate, UNUserNotificationCenterDelegate>
@property NSWindow *window;
@property WKWebView *web;
@property NSStatusItem *item;
@property NSMenuItem *line, *toggle, *open, *quit;
@property NSURL *page;
@property NSString *lang;
@property BOOL dark, shown, leaving, asked, done;
@end

static Flow *flow;
static _Atomic(bool) visible;

@implementation Flow

- (void)applicationDidFinishLaunching:(NSNotification *)n {
	// 从命令行又开了一个：把原来的拿到前面。
	NSString *me = NSBundle.mainBundle.bundleIdentifier;
	if (me) for (NSRunningApplication *a in [NSRunningApplication runningApplicationsWithBundleIdentifier:me])
		if (a.processIdentifier != getpid()) {
			[NSWorkspace.sharedWorkspace openURL:NSBundle.mainBundle.bundleURL];
			[a activateWithOptions:NSApplicationActivateAllWindows];
			exit(0);
		}
	[self menus];
	if (me) UNUserNotificationCenter.currentNotificationCenter.delegate = self;
	goReady();
}

// ---------- 菜单 ----------

- (void)menus {
	NSMenu *bar = [NSMenu new];
	NSMenu *(^add)(NSString *) = ^(NSString *title) {
		NSMenuItem *i = [NSMenuItem new];
		NSMenu *m = [[NSMenu alloc] initWithTitle:title];
		i.submenu = m;
		[bar addItem:i];
		return m;
	};
	NSMenu *app = add(@"Flow");
	[app addItemWithTitle:L(@"关于 Flow", @"About Flow") action:@selector(orderFrontStandardAboutPanel:) keyEquivalent:@""];
	[app addItem:NSMenuItem.separatorItem];
	[app addItemWithTitle:L(@"设置…", @"Settings…") action:@selector(settings:) keyEquivalent:@","].target = self;
	[app addItem:NSMenuItem.separatorItem];
	[app addItemWithTitle:L(@"隐藏 Flow", @"Hide Flow") action:@selector(hide:) keyEquivalent:@"h"];
	[app addItemWithTitle:L(@"隐藏其他", @"Hide Others") action:@selector(hideOtherApplications:) keyEquivalent:@"h"].keyEquivalentModifierMask = NSEventModifierFlagCommand | NSEventModifierFlagOption;
	[app addItem:NSMenuItem.separatorItem];
	[app addItemWithTitle:L(@"退出 Flow", @"Quit Flow") action:@selector(terminate:) keyEquivalent:@"q"];
	// 有这一栏，输入框里才能用 Cmd+C、Cmd+V、Cmd+A。
	NSMenu *edit = add(L(@"编辑", @"Edit"));
	[edit addItemWithTitle:L(@"撤销", @"Undo") action:@selector(undo:) keyEquivalent:@"z"];
	[edit addItemWithTitle:L(@"重做", @"Redo") action:@selector(redo:) keyEquivalent:@"Z"];
	[edit addItem:NSMenuItem.separatorItem];
	[edit addItemWithTitle:L(@"剪切", @"Cut") action:@selector(cut:) keyEquivalent:@"x"];
	[edit addItemWithTitle:L(@"拷贝", @"Copy") action:@selector(copy:) keyEquivalent:@"c"];
	[edit addItemWithTitle:L(@"粘贴", @"Paste") action:@selector(paste:) keyEquivalent:@"v"];
	[edit addItemWithTitle:L(@"全选", @"Select All") action:@selector(selectAll:) keyEquivalent:@"a"];
	NSMenu *win = add(L(@"窗口", @"Window"));
	[win addItemWithTitle:L(@"关闭", @"Close") action:@selector(performClose:) keyEquivalent:@"w"];
	[win addItemWithTitle:L(@"最小化", @"Minimize") action:@selector(performMiniaturize:) keyEquivalent:@"m"];
	NSApp.mainMenu = bar;
	NSApp.windowsMenu = win;
}

- (void)settings:(id)sender {
	[self show];
	[self.web evaluateJavaScript:@"go('settings')" completionHandler:nil];
}

// 三个圆点加外圈，和程序图标一样。运行是实心，停止是空心，中断多一条斜线。
- (NSImage *)icon:(NSString *)look {
	NSImage *image = [NSImage imageWithSize:NSMakeSize(18, 18) flipped:NO drawingHandler:^BOOL(NSRect r) {
		[NSColor.blackColor set];
		NSPoint c = NSMakePoint(9, 8.2);
		CGFloat big = 5.6, dot = 2.4;
		BOOL solid = [look isEqual:@"on"] || [look isEqual:@"broken"];
		for (int i = 0; i < 3; i++) {
			CGFloat at = 90 + i * 120, a = at * M_PI / 180;
			NSBezierPath *arc = [NSBezierPath bezierPath];
			[arc appendBezierPathWithArcWithCenter:c radius:big startAngle:at + 36 endAngle:at + 84];
			arc.lineWidth = 1.4;
			arc.lineCapStyle = NSLineCapStyleRound;
			[arc stroke];
			CGFloat s = solid ? dot : dot - 0.6;
			NSBezierPath *p = [NSBezierPath bezierPathWithOvalInRect:NSMakeRect(c.x + big * cos(a) - s, c.y + big * sin(a) - s, 2 * s, 2 * s)];
			p.lineWidth = 1.2;
			if (solid || ([look isEqual:@"wait"] && i == 0)) [p fill]; else [p stroke];
		}
		if ([look isEqual:@"broken"]) {
			NSBezierPath *cut = [NSBezierPath bezierPath];
			[cut moveToPoint:NSMakePoint(2.5, 1.5)];
			[cut lineToPoint:NSMakePoint(15.5, 16.5)];
			cut.lineCapStyle = NSLineCapStyleRound;
			NSGraphicsContext.currentContext.compositingOperation = NSCompositingOperationClear;
			cut.lineWidth = 4;
			[cut stroke];
			NSGraphicsContext.currentContext.compositingOperation = NSCompositingOperationSourceOver;
			cut.lineWidth = 1.6;
			[cut stroke];
		}
		return YES;
	}];
	image.template = YES;
	return image;
}

- (void)status:(NSDictionary *)s {
	if (!self.item) {
		self.item = [NSStatusBar.systemStatusBar statusItemWithLength:NSSquareStatusItemLength];
		NSMenu *m = [NSMenu new];
		m.autoenablesItems = NO;
		self.line = [m addItemWithTitle:@"" action:nil keyEquivalent:@""];
		self.line.enabled = NO;
		[m addItem:NSMenuItem.separatorItem];
		self.open = [m addItemWithTitle:@"" action:@selector(show) keyEquivalent:@""];
		self.toggle = [m addItemWithTitle:@"" action:@selector(switchOn:) keyEquivalent:@""];
		[m addItem:NSMenuItem.separatorItem];
		self.quit = [m addItemWithTitle:@"" action:@selector(terminate:) keyEquivalent:@""];
		self.open.target = self.toggle.target = self;
		self.quit.target = NSApp;
		self.item.menu = m;
	}
	self.line.title = s[@"line"];
	self.toggle.title = s[@"toggle"];
	self.toggle.enabled = [s[@"canToggle"] boolValue];
	self.open.title = L(@"打开 Flow", @"Open Flow");
	self.quit.title = L(@"退出 Flow", @"Quit Flow");
	self.item.button.image = [self icon:s[@"look"]];
	self.item.button.toolTip = [@"Flow · " stringByAppendingString:s[@"line"]];
	self.item.button.accessibilityLabel = self.item.button.toolTip;
	if (![self.lang isEqual:s[@"lang"]]) {
		if (self.lang) [self menus];
		self.lang = s[@"lang"];
	}
}

- (void)switchOn:(id)sender { goToggle(); }

// ---------- 窗口 ----------

- (void)paint {
	self.window.appearance = [NSAppearance appearanceNamed:self.dark ? NSAppearanceNameDarkAqua : NSAppearanceNameAqua];
	// 和网页的底色一样，标题栏连成一片，打开时也不闪。
	NSColor *c = self.dark ? [NSColor colorWithSRGBRed:0x12 / 255. green:0x13 / 255. blue:0x16 / 255. alpha:1]
	                       : [NSColor colorWithSRGBRed:0xee / 255. green:0xed / 255. blue:0xf1 / 255. alpha:1];
	self.window.backgroundColor = c;
	self.web.underPageBackgroundColor = c;
}

- (void)openPage:(NSURL *)page {
	self.page = page;
	NSRect room = NSScreen.mainScreen.visibleFrame;
	NSRect size = NSMakeRect(0, 0, MIN(1060, room.size.width), MIN(720, room.size.height - 40));
	self.window = [[NSWindow alloc] initWithContentRect:size
		styleMask:NSWindowStyleMaskTitled | NSWindowStyleMaskClosable | NSWindowStyleMaskMiniaturizable | NSWindowStyleMaskResizable | NSWindowStyleMaskFullSizeContentView
		backing:NSBackingStoreBuffered defer:NO];
	self.window.title = @"Flow";
	self.window.titlebarAppearsTransparent = YES;
	self.window.titleVisibility = NSWindowTitleHidden;
	self.window.releasedWhenClosed = NO;
	self.window.contentMinSize = NSMakeSize(370, 560);
	self.window.delegate = self;
	[self.window center];
	self.window.frameAutosaveName = @"main";

	WKWebViewConfiguration *c = [WKWebViewConfiguration new];
	c.websiteDataStore = WKWebsiteDataStore.nonPersistentDataStore;
	self.web = [[WKWebView alloc] initWithFrame:size configuration:c];
	[self.web setValue:@NO forKey:@"drawsBackground"];
	self.web.navigationDelegate = self;
	self.web.UIDelegate = self;
	NSView *all = [[NSView alloc] initWithFrame:size];
	self.web.autoresizingMask = NSViewWidthSizable | NSViewHeightSizable;
	[all addSubview:self.web];
	// 高度和网页里 .mac 留的空白一样，不会挡住按钮。
	Grip *grip = [[Grip alloc] initWithFrame:NSMakeRect(0, size.size.height - 32, size.size.width, 32)];
	grip.autoresizingMask = NSViewWidthSizable | NSViewMinYMargin;
	grip.below = self.web;
	[all addSubview:grip];
	self.window.contentView = all;
	self.window.initialFirstResponder = self.web;
	[self paint];
	[self.web loadRequest:[NSURLRequest requestWithURL:page]];
	[self show];
}

- (void)show {
	if (!self.window) return;
	if (NSApp.activationPolicy != NSApplicationActivationPolicyRegular) NSApp.activationPolicy = NSApplicationActivationPolicyRegular;
	[self.window makeKeyAndOrderFront:nil];
	[NSApp activateIgnoringOtherApps:YES];
	visible = true;
}

- (BOOL)windowShouldClose:(NSWindow *)w {
	if (!goStay()) {
		[NSApp terminate:nil];
		return NO;
	}
	[w orderOut:nil];
	visible = false;
	// 只留菜单栏，Dock 里不占位置。
	NSApp.activationPolicy = NSApplicationActivationPolicyAccessory;
	return NO;
}

- (void)windowDidMiniaturize:(NSNotification *)n { visible = false; }
- (void)windowDidDeminiaturize:(NSNotification *)n { visible = true; }

- (BOOL)applicationShouldHandleReopen:(NSApplication *)a hasVisibleWindows:(BOOL)v { [self show]; return NO; }
- (BOOL)applicationShouldTerminateAfterLastWindowClosed:(NSApplication *)a { return NO; }
- (BOOL)applicationSupportsSecureRestorableState:(NSApplication *)a { return YES; }

// 退出前先让后台进程停止代理，好了再走。
- (NSApplicationTerminateReply)applicationShouldTerminate:(NSApplication *)a {
	if (self.done || !self.page) return NSTerminateNow;
	if (!self.leaving) {
		self.leaving = YES;
		[self.window orderOut:nil];
		goLeave();
	}
	return NSTerminateLater;
}

// ---------- 网页 ----------

// 窗口里只放 Flow 自己的页面，别的网址交给浏览器。
- (void)webView:(WKWebView *)w decidePolicyForNavigationAction:(WKNavigationAction *)a decisionHandler:(void (^)(WKNavigationActionPolicy))answer {
	NSURL *to = a.request.URL;
	if ([to.host isEqual:self.page.host] && [to.port isEqual:self.page.port]) return answer(WKNavigationActionPolicyAllow);
	if ([to.scheme isEqual:@"https"] && a.navigationType == WKNavigationTypeLinkActivated) [NSWorkspace.sharedWorkspace openURL:to];
	answer(WKNavigationActionPolicyCancel);
}

- (void)webViewWebContentProcessDidTerminate:(WKWebView *)w { [w loadRequest:[NSURLRequest requestWithURL:self.page]]; }

// 没有这个，「选图片」和「本地文件」点了没反应。
- (void)webView:(WKWebView *)w runOpenPanelWithParameters:(WKOpenPanelParameters *)p initiatedByFrame:(WKFrameInfo *)f completionHandler:(void (^)(NSArray<NSURL *> *))answer {
	NSOpenPanel *panel = NSOpenPanel.openPanel;
	panel.allowsMultipleSelection = p.allowsMultipleSelection;
	panel.canChooseDirectories = NO;
	[panel beginSheetModalForWindow:self.window completionHandler:^(NSModalResponse r) { answer(r == NSModalResponseOK ? panel.URLs : nil); }];
}

// ---------- 通知 ----------

- (void)notify:(NSString *)title text:(NSString *)text {
	if (!NSBundle.mainBundle.bundleIdentifier) return; // 不在 App 里运行，系统会直接让程序崩掉
	UNUserNotificationCenter *center = UNUserNotificationCenter.currentNotificationCenter;
	[center requestAuthorizationWithOptions:UNAuthorizationOptionAlert completionHandler:^(BOOL ok, NSError *e) {
		if (!ok) return;
		UNMutableNotificationContent *c = [UNMutableNotificationContent new];
		c.title = title;
		c.body = text;
		[center addNotificationRequest:[UNNotificationRequest requestWithIdentifier:NSUUID.UUID.UUIDString content:c trigger:nil] withCompletionHandler:nil];
	}];
}

- (void)userNotificationCenter:(UNUserNotificationCenter *)c didReceiveNotificationResponse:(UNNotificationResponse *)r withCompletionHandler:(void (^)(void))done {
	onMain(^{ [self show]; });
	done();
}

@end

// ---------- 给 Go 用的 ----------

void flowRun(void) {
	@autoreleasepool {
		flow = [Flow new];
		NSApplication *app = NSApplication.sharedApplication;
		app.activationPolicy = NSApplicationActivationPolicyRegular;
		app.delegate = flow;
		[app run];
	}
}

void flowOpen(const char *url, bool dark) {
	NSURL *page = [NSURL URLWithString:S(url)];
	onMain(^{ flow.dark = dark; [flow openPage:page]; });
}

void flowDark(bool dark) { onMain(^{ flow.dark = dark; [flow paint]; }); }

void flowStatus(const char *json) {
	NSDictionary *s = [NSJSONSerialization JSONObjectWithData:[NSData dataWithBytes:json length:strlen(json)] options:0 error:nil];
	if (s) onMain(^{ [flow status:s]; });
}

void flowNotify(const char *title, const char *text) {
	NSString *a = S(title), *b = S(text);
	onMain(^{ [flow notify:a text:b]; });
}

bool flowVisible(void) { return visible; }

bool flowConfirm(const char *title, const char *text, const char *yes, const char *no) {
	NSString *a = S(title), *b = S(text), *y = S(yes), *n = S(no);
	__block bool ok = false;
	dispatch_sync(dispatch_get_main_queue(), ^{
		NSAlert *box = [NSAlert new];
		box.messageText = a;
		box.informativeText = b;
		[box addButtonWithTitle:y];
		if (n.length) [box addButtonWithTitle:n];
		[NSApp activateIgnoringOtherApps:YES];
		ok = [box runModal] == NSAlertFirstButtonReturn;
	});
	return ok;
}

void flowEnd(void) {
	onMain(^{
		flow.done = YES;
		if (flow.leaving) [NSApp replyToApplicationShouldTerminate:YES]; else [NSApp terminate:nil];
	});
}
