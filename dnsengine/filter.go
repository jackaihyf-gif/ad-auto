package dnsengine

import (
	"encoding/binary"
	"errors"
	"strings"
	"sync/atomic"

	"golang.org/x/net/dns/dnsmessage"
)

// Resolver forwards wire-format questions on Android's underlying network.
type Resolver interface {
	Exchange(query []byte) ([]byte, error)
}

type filter struct {
	rules    map[string]struct{}
	blocked  atomic.Int64
	queries  atomic.Int64
	upstream Resolver
}

func newFilter(text string, upstream Resolver) (*filter, error) {
	f := &filter{rules: make(map[string]struct{}), upstream: upstream}
	for _, line := range strings.Split(text, "\n") {
		line = strings.TrimSpace(line)
		if line == "" || strings.HasPrefix(line, "#") || strings.HasPrefix(line, "!") {
			continue
		}
		domain, ok := strings.CutPrefix(line, "||")
		if !ok || !strings.HasSuffix(domain, "^") {
			return nil, errors.New("unsupported bundled DNS rule")
		}
		domain = strings.TrimSuffix(domain, "^")
		if domain == "" || strings.ContainsAny(domain, "*/|^$@ ") {
			return nil, errors.New("invalid bundled DNS domain")
		}
		f.rules[strings.ToLower(domain)] = struct{}{}
	}
	if len(f.rules) == 0 {
		return nil, errors.New("empty DNS rules")
	}
	return f, nil
}

func (f *filter) matches(name string) bool {
	name = strings.ToLower(strings.TrimSuffix(name, "."))
	for {
		if _, ok := f.rules[name]; ok {
			return true
		}
		pos := strings.IndexByte(name, '.')
		if pos < 0 {
			return false
		}
		name = name[pos+1:]
	}
}

func localResponse(query *dnsmessage.Message, code dnsmessage.RCode, tc bool) []byte {
	response := dnsmessage.Message{
		Header: dnsmessage.Header{ID: query.ID, Response: true, RecursionDesired: query.RecursionDesired,
			RecursionAvailable: true, RCode: code, Truncated: tc, CheckingDisabled: query.CheckingDisabled},
		Questions: query.Questions,
	}
	wire, _ := response.Pack()
	return wire
}

func (f *filter) answer(wire []byte, datagram bool) []byte {
	var query dnsmessage.Message
	if len(wire) < 12 || binary.BigEndian.Uint16(wire[4:6]) != 1 || query.Unpack(wire) != nil ||
		query.Response || query.OpCode != 0 {
		return nil
	}
	f.queries.Add(1)
	if f.matches(query.Questions[0].Name.String()) {
		f.blocked.Add(1)
		return localResponse(&query, dnsmessage.RCodeNameError, false)
	}
	reply, err := f.upstream.Exchange(wire)
	if err != nil || len(reply) < 12 || len(reply) > 65535 || binary.BigEndian.Uint16(reply) != query.ID || reply[2]&0x80 == 0 {
		return localResponse(&query, dnsmessage.RCodeServerFailure, false)
	}
	if datagram {
		limit := 512
		for _, rr := range query.Additionals {
			if rr.Header.Type == dnsmessage.TypeOPT {
				limit = min(1232, max(512, int(rr.Header.Class)))
				break
			}
		}
		if len(reply) > limit {
			return localResponse(&query, dnsmessage.RCodeSuccess, true)
		}
	}
	return reply
}
