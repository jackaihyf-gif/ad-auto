package dnsengine

import (
	"bytes"
	"errors"
	"testing"

	"golang.org/x/net/dns/dnsmessage"
)

type upstreamFunc func([]byte) ([]byte, error)

func (fn upstreamFunc) Exchange(q []byte) ([]byte, error) { return fn(q) }

func question(t *testing.T, name string) []byte {
	t.Helper()
	msg := dnsmessage.Message{Header: dnsmessage.Header{ID: 42, RecursionDesired: true},
		Questions: []dnsmessage.Question{{Name: dnsmessage.MustNewName(name), Type: dnsmessage.TypeAAAA, Class: dnsmessage.ClassINET}}}
	b, err := msg.Pack()
	if err != nil {
		t.Fatal(err)
	}
	return b
}

func TestRuleScopeAndWireAnswer(t *testing.T) {
	calls := 0
	f, err := newFilter("# snapshot\n||ad.example.test^\n", upstreamFunc(func(w []byte) ([]byte, error) {
		calls++
		reply := bytes.Clone(w)
		reply[2] |= 0x80
		return reply, nil
	}))
	if err != nil {
		t.Fatal(err)
	}
	for _, name := range []string{"ad.example.test.", "Child.AD.example.test.", "notad.example.test.", "example.test."} {
		var msg dnsmessage.Message
		if err := msg.Unpack(f.answer(question(t, name), true)); err != nil {
			t.Fatal(err)
		}
		if !msg.Response || msg.ID != 42 || len(msg.Questions) != 1 || msg.Questions[0].Name.String() != name {
			t.Fatalf("invalid reply for %s", name)
		}
		if (msg.RCode == dnsmessage.RCodeNameError) != (calls == 0) {
			t.Fatalf("wrong decision for %s", name)
		}
	}
	if calls != 2 || f.blocked.Load() != 2 || f.queries.Load() != 4 {
		t.Fatal("incorrect counters or upstream calls")
	}
}

func TestTruncationAndFailure(t *testing.T) {
	q := question(t, "test.example.")
	large := append(bytes.Clone(q), make([]byte, 1400)...)
	large[2] |= 0x80
	f, _ := newFilter("||ad.example^", upstreamFunc(func([]byte) ([]byte, error) { return large, nil }))
	if f.answer(q, true)[2]&2 == 0 || !bytes.Equal(f.answer(q, false), large) {
		t.Fatal("TCP retry lost")
	}
	f.upstream = upstreamFunc(func([]byte) ([]byte, error) { return nil, errors.New("offline") })
	if r := f.answer(q, false); r[3]&15 != 2 {
		t.Fatal("expected SERVFAIL")
	}
	if f.answer([]byte{0}, true) != nil {
		t.Fatal("accepted incomplete query")
	}
	if _, err := newFilter("||ad.example^\nunrecognized", nil); err == nil {
		t.Fatal("silently accepted unsupported rule")
	}
}
