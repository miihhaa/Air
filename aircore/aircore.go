package aircore

import (
	"context"
	"errors"
	"fmt"
	"net/netip"
	"os"
	"runtime/debug"
	"sync"
	"syscall"

	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/adapter"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/include"
	sblog "github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	tun "github.com/sagernet/sing-tun"
	"github.com/sagernet/sing/common/control"
	"github.com/sagernet/sing/common/json"
	"github.com/sagernet/sing/common/logger"
	"github.com/sagernet/sing/common/x/list"
	"github.com/sagernet/sing/service"
)

type Platform interface {
	Protect(fd int32) bool
	OpenTun(mtu int32) (int32, error)
	FindConnectionOwner(ipProtocol int32, srcAddr string, srcPort int32, dstAddr string, dstPort int32) (int32, error)
	PackageNameByUid(uid int32) string
	OnLog(level int32, message string)
}

var (
	mu              sync.Mutex
	activeBox       *box.Box
	activeCancel    context.CancelFunc
	uidPackageCache sync.Map
)

func Init(workDir string, memLimitMB int64) {
	if workDir != "" {
		_ = os.MkdirAll(workDir, 0o755)
		_ = os.Chdir(workDir)
	}
	if memLimitMB < 32 {
		memLimitMB = 96
	}
	debug.SetGCPercent(50)
	debug.SetMemoryLimit(memLimitMB << 20)
}

func Version() string {
	return "sing-box " + C.Version
}

func ClearUidCache() {
	uidPackageCache.Range(func(k, _ any) bool {
		uidPackageCache.Delete(k)
		return true
	})
}

func IsRunning() bool {
	mu.Lock()
	defer mu.Unlock()
	return activeBox != nil
}

func Start(configJSON string, platform Platform) error {
	mu.Lock()
	defer mu.Unlock()

	if activeBox != nil {
		return errors.New("aircore already running")
	}
	if platform == nil {
		return errors.New("platform callback is nil")
	}

	ctx, cancel := context.WithCancel(context.Background())
	ctx = include.Context(ctx)
	ctx = service.ContextWithDefaultRegistry(ctx)

	wrapper := &platformWrapper{p: platform}
	service.MustRegister[adapter.PlatformInterface](ctx, wrapper)

	options, err := json.UnmarshalExtendedContext[option.Options](ctx, []byte(configJSON))
	if err != nil {
		cancel()
		return fmt.Errorf("decode sing-box config: %w", err)
	}

	instance, err := box.New(box.Options{
		Options:           options,
		Context:           ctx,
		PlatformLogWriter: &logWriter{p: platform},
	})
	if err != nil {
		cancel()
		return fmt.Errorf("create sing-box instance: %w", err)
	}

	if err := instance.Start(); err != nil {
		_ = instance.Close()
		cancel()
		return fmt.Errorf("start sing-box instance: %w", err)
	}

	activeBox = instance
	activeCancel = cancel
	return nil
}

func Stop() error {
	mu.Lock()
	defer mu.Unlock()

	if activeCancel != nil {
		activeCancel()
		activeCancel = nil
	}
	var err error
	if activeBox != nil {
		err = activeBox.Close()
		activeBox = nil
	}
	go debug.FreeOSMemory()
	return err
}

type logWriter struct {
	p Platform
}

func (l *logWriter) WriteMessage(level sblog.Level, message string) {
	if l.p != nil {
		l.p.OnLog(int32(level), message)
	}
}

// Stub DefaultInterfaceMonitor to bypass Android SELinux netlink restrictions
type androidInterfaceMonitor struct {
	myInterfaces []string
}

var _ tun.DefaultInterfaceMonitor = (*androidInterfaceMonitor)(nil)

func (m *androidInterfaceMonitor) Start() error                           { return nil }
func (m *androidInterfaceMonitor) Close() error                           { return nil }
func (m *androidInterfaceMonitor) DefaultInterface() *control.Interface   { return nil }
func (m *androidInterfaceMonitor) OverrideAndroidVPN() bool               { return false }
func (m *androidInterfaceMonitor) AndroidVPNEnabled() bool                { return true }
func (m *androidInterfaceMonitor) RegisterCallback(cb tun.DefaultInterfaceUpdateCallback) *list.Element[tun.DefaultInterfaceUpdateCallback] {
	return nil
}
func (m *androidInterfaceMonitor) UnregisterCallback(el *list.Element[tun.DefaultInterfaceUpdateCallback]) {}
func (m *androidInterfaceMonitor) RegisterMyInterface(name string) {
	m.myInterfaces = append(m.myInterfaces, name)
}
func (m *androidInterfaceMonitor) MyInterfaces() []string { return m.myInterfaces }

type platformWrapper struct {
	p Platform
}

var _ adapter.PlatformInterface = (*platformWrapper)(nil)

func (w *platformWrapper) Initialize(networkManager adapter.NetworkManager) error { return nil }
func (w *platformWrapper) UsePlatformAutoDetectInterfaceControl() bool            { return true }
func (w *platformWrapper) AutoDetectInterfaceControl(fd int) error {
	if !w.p.Protect(int32(fd)) {
		return errors.New("protect socket failed")
	}
	return nil
}
func (w *platformWrapper) UsePlatformInterface() bool { return true }
func (w *platformWrapper) OpenInterface(options *tun.Options, platformOptions option.TunPlatformOptions) (tun.Tun, error) {
	mtu := int32(options.MTU)
	if mtu <= 0 {
		mtu = 9000
	}
	fd, err := w.p.OpenTun(mtu)
	if err != nil {
		return nil, err
	}
	dupFd, err := syscall.Dup(int(fd))
	if err != nil {
		return nil, fmt.Errorf("dup tun fd: %w", err)
	}
	options.FileDescriptor = dupFd
	return tun.New(*options)
}
func (w *platformWrapper) ProcessPlatformOptions(options option.TunPlatformOptions) error { return nil }
func (w *platformWrapper) UsePlatformDefaultInterfaceMonitor() bool                       { return true }
func (w *platformWrapper) CreateDefaultInterfaceMonitor(l logger.Logger) tun.DefaultInterfaceMonitor {
	return &androidInterfaceMonitor{}
}
func (w *platformWrapper) UsePlatformNetworkInterfaces() bool { return false }
func (w *platformWrapper) NetworkInterfaces() ([]adapter.NetworkInterface, error) {
	return nil, nil
}
func (w *platformWrapper) UnderNetworkExtension() bool             { return false }
func (w *platformWrapper) UnderAppStore() bool                     { return false }
func (w *platformWrapper) NetworkExtensionIncludeAllNetworks() bool { return false }
func (w *platformWrapper) ClearDNSCache()                          {}
func (w *platformWrapper) RequestPermissionForWIFIState() error    { return nil }
func (w *platformWrapper) ReadWIFIState(ctx context.Context) adapter.WIFIState {
	return adapter.WIFIState{}
}
func (w *platformWrapper) UsePlatformConnectionOwnerFinder() bool { return true }
func (w *platformWrapper) FindConnectionOwner(req *adapter.FindConnectionOwnerRequest) (*adapter.ConnectionOwner, error) {
	uid, err := w.p.FindConnectionOwner(
		req.IpProtocol,
		req.SourceAddress,
		req.SourcePort,
		req.DestinationAddress,
		req.DestinationPort,
	)
	if err != nil || uid < 0 {
		return nil, err
	}
	var pkg string
	if cached, ok := uidPackageCache.Load(uid); ok {
		pkg = cached.(string)
	} else {
		pkg = w.p.PackageNameByUid(uid)
		if pkg != "" {
			uidPackageCache.Store(uid, pkg)
		}
	}
	owner := &adapter.ConnectionOwner{UserId: uid}
	if pkg != "" {
		owner.AndroidPackageNames = []string{pkg}
	}
	return owner, nil
}
func (w *platformWrapper) UsePlatformWIFIMonitor() bool                              { return false }
func (w *platformWrapper) UsePlatformNotification() bool                             { return false }
func (w *platformWrapper) SendNotification(n *adapter.Notification) error            { return nil }
func (w *platformWrapper) CancelNotification(id string, typeID int32) error          { return nil }
func (w *platformWrapper) MyInterfaceAddress() []netip.Addr                          { return nil }
func (w *platformWrapper) UsePlatformNeighborResolver() bool                         { return false }
func (w *platformWrapper) StartNeighborMonitor(l adapter.NeighborUpdateListener) error { return nil }
func (w *platformWrapper) CloseNeighborMonitor(l adapter.NeighborUpdateListener) error { return nil }
func (w *platformWrapper) UsePlatformShell() bool                                    { return false }
func (w *platformWrapper) CheckPlatformShell() error                                 { return errors.New("unsupported") }
func (w *platformWrapper) OpenShellSession(u *adapter.PlatformUser, cmd string, env []string, term string, rows, cols int32) (adapter.ShellSession, error) {
	return nil, errors.New("unsupported")
}
func (w *platformWrapper) LookupUser(username string) (*adapter.PlatformUser, error) {
	return nil, errors.New("unsupported")
}
func (w *platformWrapper) LookupSFTPServer() (string, error)    { return "", errors.New("unsupported") }
func (w *platformWrapper) ReadSystemSSHHostKey() ([]byte, error) { return nil, errors.New("unsupported") }
func (w *platformWrapper) TailscaleHostname() string            { return "" }
func (w *platformWrapper) UsePlatformBridge() bool              { return false }
func (w *platformWrapper) CreateBridge(o adapter.BridgeOptions) (adapter.BridgeSession, error) {
	return nil, errors.New("unsupported")
}
