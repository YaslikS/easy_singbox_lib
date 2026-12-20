package group

import (
	"context"
	"errors"
	"fmt"
	"hash/fnv"
	"net"
	"net/url"
	"slices"
	"sort"
	"sync"
	"sync/atomic"
	"time"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/outbound"
	"github.com/sagernet/sing-box/common/urltest"
	"github.com/sagernet/sing-box/log"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
	"github.com/sagernet/sing/service"
)

const balancerType = "easyvpn-balancer"

type BalancerOptions struct {
	Outbounds       []string `json:"outbounds"`
	Strategy        string   `json:"strategy"`
	ProbeURL        string   `json:"probe_url,omitempty"`
	IntervalSeconds int      `json:"probe_interval_seconds,omitempty"`
}

func RegisterEasyVPNBalancer(registry *outbound.Registry) {
	outbound.Register[BalancerOptions](registry, balancerType, newBalancer)
}

type balancer struct {
	outbound.Adapter
	manager adapter.OutboundManager
	ctx     context.Context
	logger  log.ContextLogger
	options BalancerOptions
	members []adapter.Outbound
	nextTCP atomic.Uint64
	nextUDP atomic.Uint64
	health  atomic.Pointer[map[string]uint16]
}

func newBalancer(ctx context.Context, _ adapter.Router, logger log.ContextLogger, tag string, options BalancerOptions) (adapter.Outbound, error) {
	switch options.Strategy {
	case "round-robin", "consistent-hashing", "sticky-sessions":
	default:
		return nil, fmt.Errorf("unknown balancing strategy: %q", options.Strategy)
	}
	if len(options.Outbounds) == 0 {
		return nil, errors.New("balancer requires at least one outbound")
	}
	if options.ProbeURL == "" {
		options.ProbeURL = "https://www.gstatic.com/generate_204"
	}
	endpoint, err := url.Parse(options.ProbeURL)
	if err != nil || endpoint.Scheme != "https" || endpoint.Hostname() == "" || endpoint.User != nil || endpoint.Fragment != "" {
		return nil, errors.New("balancer probe requires an HTTPS URL")
	}
	if options.IntervalSeconds == 0 {
		options.IntervalSeconds = 30
	}
	if options.IntervalSeconds < 10 || options.IntervalSeconds > 3600 {
		return nil, errors.New("balancer probe interval must be between 10 and 3600 seconds")
	}
	return &balancer{
		Adapter: outbound.NewAdapter(balancerType, tag, []string{N.NetworkTCP, N.NetworkUDP}, options.Outbounds),
		manager: service.FromContext[adapter.OutboundManager](ctx),
		ctx:     ctx,
		logger:  logger,
		options: options,
	}, nil
}

func (b *balancer) Start(stage adapter.StartStage, scope *adapter.Scope) error {
	switch stage {
	case adapter.StartStateStart:
		for _, tag := range b.options.Outbounds {
			member, found := b.manager.Outbound(tag)
			if !found {
				return fmt.Errorf("balancer outbound not found: %s", tag)
			}
			b.members = append(b.members, member)
		}
	case adapter.StartStateStarted:
		ctx, cancel := context.WithCancel(b.ctx)
		var worker sync.WaitGroup
		worker.Add(1)
		go func() {
			defer worker.Done()
			b.checkHealth(ctx)
		}()
		scope.Add(func() error {
			cancel()
			worker.Wait()
			return nil
		})
	}
	return nil
}

func (b *balancer) checkHealth(ctx context.Context) {
	history := urltest.NewHistoryStorage()
	ticker := time.NewTicker(time.Duration(b.options.IntervalSeconds) * time.Second)
	defer ticker.Stop()
	for {
		result := URLTestOutbounds(ctx, b.manager, history, b.logger, b.members,
			b.options.ProbeURL, 0, true)
		b.health.Store(&result)
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		}
	}
}

func (b *balancer) candidates(ctx context.Context, network string, destination M.Socksaddr) []adapter.Outbound {
	var available, unresponsive []adapter.Outbound
	health := b.health.Load()
	for _, member := range b.members {
		if !slices.Contains(member.Network(), network) {
			continue
		}
		if health != nil {
			if _, reachable := (*health)[member.Tag()]; !reachable {
				unresponsive = append(unresponsive, member)
				continue
			}
		}
		available = append(available, member)
	}
	if len(available) == 0 {
		available, unresponsive = unresponsive, nil
	}
	if len(available) < 2 {
		return append(available, unresponsive...)
	}
	if b.options.Strategy == "round-robin" {
		counter := &b.nextTCP
		if network == N.NetworkUDP {
			counter = &b.nextUDP
		}
		offset := int((counter.Add(1) - 1) % uint64(len(available)))
		ordered := make([]adapter.Outbound, 0, len(available)+len(unresponsive))
		ordered = append(ordered, available[offset:]...)
		ordered = append(ordered, available[:offset]...)
		return append(ordered, unresponsive...)
	}
	key := destination.AddrString()
	if b.options.Strategy == "sticky-sessions" {
		if metadata := adapter.ContextFrom(ctx); metadata != nil {
			key = metadata.Source.AddrString() + "\x00" + metadata.User + "\x00" + key
		}
	}
	sort.SliceStable(available, func(i, j int) bool {
		return rank(key, available[i].Tag()) > rank(key, available[j].Tag())
	})
	return append(available, unresponsive...)
}

func rank(key, tag string) uint64 {
	hash := fnv.New64a()
	hash.Write([]byte(tag))
	hash.Write([]byte{0})
	hash.Write([]byte(key))
	return hash.Sum64()
}

func (b *balancer) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	return tryMembers(ctx, b.candidates(ctx, network, destination), func(member adapter.Outbound) (net.Conn, error) {
		return member.DialContext(ctx, network, destination)
	})
}

func (b *balancer) ListenPacket(ctx context.Context, destination M.Socksaddr) (net.PacketConn, error) {
	return tryMembers(ctx, b.candidates(ctx, N.NetworkUDP, destination), func(member adapter.Outbound) (net.PacketConn, error) {
		return member.ListenPacket(ctx, destination)
	})
}

func tryMembers[T any](ctx context.Context, members []adapter.Outbound, dial func(adapter.Outbound) (T, error)) (T, error) {
	var zero T
	if len(members) == 0 {
		return zero, errors.New("no balancer outbound supports the requested network")
	}
	var lastError error
	for _, member := range members {
		if err := ctx.Err(); err != nil {
			return zero, err
		}
		connection, err := dial(member)
		if err == nil {
			return connection, nil
		}
		lastError = err
	}
	return zero, lastError
}
