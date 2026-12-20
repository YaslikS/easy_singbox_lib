package group

import (
	"context"
	"errors"
	"reflect"
	"testing"

	"github.com/sagernet/sing-box/adapter"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

type testBalancerMember struct {
	adapter.Outbound
	tag      string
	networks []string
}

func testMember(tag string, networks ...string) adapter.Outbound {
	return &testBalancerMember{
		tag:      tag,
		networks: networks,
	}
}

func (m *testBalancerMember) Tag() string { return m.tag }

func (m *testBalancerMember) Network() []string { return m.networks }

func tags(members []adapter.Outbound) []string {
	result := make([]string, len(members))
	for index, member := range members {
		result[index] = member.Tag()
	}
	return result
}

func TestBalancerRoundRobinSkipsFailedAndUnsupportedMembers(t *testing.T) {
	b := &balancer{
		options: BalancerOptions{Strategy: "round-robin"},
		members: []adapter.Outbound{
			testMember("a", N.NetworkTCP),
			testMember("b", N.NetworkTCP, N.NetworkUDP),
			testMember("failed", N.NetworkTCP),
		},
	}
	b.health.Store(&map[string]uint16{"a": 20, "b": 35})
	for _, expected := range [][]string{{"a", "b", "failed"}, {"b", "a", "failed"}} {
		got := tags(b.candidates(context.Background(), N.NetworkTCP, M.Socksaddr{}))
		if !reflect.DeepEqual(got, expected) {
			t.Fatalf("got %v, want %v", got, expected)
		}
	}
	if got := tags(b.candidates(context.Background(), N.NetworkUDP, M.Socksaddr{})); !reflect.DeepEqual(got, []string{"b"}) {
		t.Fatalf("UDP candidates: %v", got)
	}
}

func TestBalancerKeepsDestinationAffinityAndRetries(t *testing.T) {
	b := &balancer{
		options: BalancerOptions{Strategy: "consistent-hashing"},
		members: []adapter.Outbound{
			testMember("a", N.NetworkTCP),
			testMember("b", N.NetworkTCP),
		},
	}
	ctx := context.Background()
	destination := M.Socksaddr{Fqdn: "example.com", Port: 443}
	first := b.candidates(ctx, N.NetworkTCP, destination)
	if again := b.candidates(ctx, N.NetworkTCP, destination); !reflect.DeepEqual(tags(first), tags(again)) {
		t.Fatalf("affinity changed: %v, %v", tags(first), tags(again))
	}
	picked, err := tryMembers(ctx, first, func(member adapter.Outbound) (string, error) {
		if member == first[0] {
			return "", errors.New("connection failed")
		}
		return member.Tag(), nil
	})
	if err != nil || picked != first[1].Tag() {
		t.Fatalf("retry returned %q, %v", picked, err)
	}
}
