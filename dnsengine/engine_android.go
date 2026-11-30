package dnsengine

import (
	"encoding/binary"
	"errors"
	"io"
	"net"
	"sync"
	"time"

	"github.com/sagernet/gvisor/pkg/tcpip"
	"github.com/sagernet/gvisor/pkg/tcpip/adapters/gonet"
	"github.com/sagernet/gvisor/pkg/tcpip/header"
	"github.com/sagernet/gvisor/pkg/tcpip/link/fdbased"
	"github.com/sagernet/gvisor/pkg/tcpip/network/ipv4"
	"github.com/sagernet/gvisor/pkg/tcpip/stack"
	"github.com/sagernet/gvisor/pkg/tcpip/transport/tcp"
	"github.com/sagernet/gvisor/pkg/tcpip/transport/udp"
)

// Only this virtual destination is routed into the TUN. Video traffic stays on the device network.
const DNSAddress = "192.0.2.2"
const ClientAddress = "192.0.2.1"

type Session struct {
	stack  *stack.Stack
	filter *filter
	udp    *gonet.UDPConn
	tcp    *gonet.TCPListener
	once   sync.Once
}

// Start borrows the descriptor until Close returns. Android owns the descriptor.
func Start(fd int, rules string, resolver Resolver) (*Session, error) {
	f, err := newFilter(rules, resolver)
	if err != nil {
		return nil, err
	}
	s := &Session{filter: f, stack: stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{udp.NewProtocol, tcp.NewProtocol},
	})}
	ok := false
	defer func() {
		if !ok {
			s.Close()
		}
	}()
	link, err := fdbased.New(&fdbased.Options{FDs: []int{fd}, MTU: 1500, ProcessorsPerChannel: 1})
	if err != nil {
		return nil, err
	}
	if e := s.stack.CreateNIC(1, link); e != nil {
		return nil, errors.New(e.String())
	}
	addr := tcpip.AddrFrom4Slice(net.ParseIP(DNSAddress).To4())
	if e := s.stack.AddProtocolAddress(1, tcpip.ProtocolAddress{Protocol: ipv4.ProtocolNumber,
		AddressWithPrefix: addr.WithPrefix()}, stack.AddressProperties{}); e != nil {
		return nil, errors.New(e.String())
	}
	s.stack.SetRouteTable([]tcpip.Route{{Destination: header.IPv4EmptySubnet, NIC: 1}})
	endpoint := tcpip.FullAddress{NIC: 1, Addr: addr, Port: 53}
	s.udp, err = gonet.DialUDP(s.stack, &endpoint, nil, ipv4.ProtocolNumber)
	if err != nil {
		return nil, err
	}
	s.tcp, err = gonet.ListenTCP(s.stack, endpoint, ipv4.ProtocolNumber)
	if err != nil {
		return nil, err
	}
	ok = true
	go s.serveUDP()
	go s.serveTCP()
	return s, nil
}

func (s *Session) serveUDP() {
	buf := make([]byte, 65535)
	slots := make(chan struct{}, 32)
	for {
		n, peer, err := s.udp.ReadFrom(buf)
		if err != nil {
			return
		}
		select {
		case slots <- struct{}{}:
			data := append([]byte(nil), buf[:n]...)
			go func() {
				defer func() { <-slots }()
				if answer := s.filter.answer(data, true); answer != nil {
					_, _ = s.udp.WriteTo(answer, peer)
				}
			}()
		default: // A saturated resolver drops datagrams; the client can retry.
		}
	}
}

func (s *Session) serveTCP() {
	slots := make(chan struct{}, 16)
	for {
		conn, err := s.tcp.Accept()
		if err != nil {
			return
		}
		select {
		case slots <- struct{}{}:
			go func() { defer func() { <-slots }(); s.handleTCP(conn) }()
		default:
			conn.Close()
		}
	}
}

func (s *Session) handleTCP(conn net.Conn) {
	defer conn.Close()
	var size [2]byte
	for {
		conn.SetDeadline(time.Now().Add(15 * time.Second))
		if _, err := io.ReadFull(conn, size[:]); err != nil {
			return
		}
		data := make([]byte, binary.BigEndian.Uint16(size[:]))
		if _, err := io.ReadFull(conn, data); err != nil {
			return
		}
		reply := s.filter.answer(data, false)
		if reply == nil {
			return
		}
		binary.BigEndian.PutUint16(size[:], uint16(len(reply)))
		if _, err := conn.Write(size[:]); err != nil {
			return
		}
		if _, err := conn.Write(reply); err != nil {
			return
		}
	}
}

func (s *Session) Blocked() int64 { return s.filter.blocked.Load() }
func (s *Session) Queries() int64 { return s.filter.queries.Load() }
func (s *Session) RuleCount() int { return len(s.filter.rules) }
func (s *Session) Close() {
	s.once.Do(func() {
		if s.udp != nil {
			s.udp.Close()
		}
		if s.tcp != nil {
			s.tcp.Close()
		}
		s.stack.Destroy()
	})
}
