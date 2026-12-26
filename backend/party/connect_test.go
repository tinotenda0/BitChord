package party

import (
	"fmt"
	"testing"

	"github.com/KabirSinghBhatia/BitChord/backend/clock"
	"github.com/KabirSinghBhatia/BitChord/backend/config"
	"github.com/KabirSinghBhatia/BitChord/backend/protocol"
)

func connectParty(t *testing.T) *Party {
	t.Helper()
	return NewPartyStore().Account("tino")
}

func join(t *testing.T, p *Party, key, app string) *Member {
	t.Helper()
	m, err := p.JoinConnect("gw:tino", key, app, "Pixel", "Tino", nil)
	if err != nil {
		t.Fatalf("join %s:%s: %v", key, app, err)
	}
	m.Connected = true
	return m
}

// play joins a device that has music coming out of it.
func play(t *testing.T, p *Party, key, app string) *Member {
	t.Helper()
	m, err := p.JoinConnect("gw:tino", key, app, "Pixel", "Tino", nil, true)
	if err != nil {
		t.Fatalf("join %s:%s: %v", key, app, err)
	}
	m.Connected = true
	return m
}

func TestOneAccountOneParty(t *testing.T) {
	s := NewPartyStore()
	if s.Account("tino") != s.Account("tino") {
		t.Fatalf("an account must always land in the same party")
	}
	if s.Account("tino") == s.Account("someone") {
		t.Fatalf("two accounts must never share a party")
	}
	if !IsAccountCode(s.Account("tino").Code) {
		t.Errorf("an account party's code must be unreachable by typing")
	}
	if s.Find(s.Account("tino").Code) != nil {
		t.Errorf("Find serves invite pages and must never return an account party")
	}
}

func TestTheSameDeviceComesBackAsItself(t *testing.T) {
	p := connectParty(t)
	first := join(t, p, "phone0001", "prod")
	firstToken := first.Token
	again := join(t, p, "phone0001", "prod")
	if again != first || len(p.Members) != 1 {
		t.Fatalf("a reconnecting device must reclaim its member, got %d members", len(p.Members))
	}
	if again.Token == firstToken {
		t.Errorf("a rejoin must mint a fresh token")
	}
}

func TestDevAndProdOnOnePhoneAreTwoBuildsOfOneDevice(t *testing.T) {
	p := connectParty(t)
	prod := join(t, p, "phone0001", "prod")
	dev := join(t, p, "phone0001", "dev")
	other := join(t, p, "phone0002", "prod")
	if prod == dev || len(p.Members) != 3 {
		t.Fatalf("each build must be its own member, got %d members", len(p.Members))
	}
	if prod.DeviceKey != dev.DeviceKey {
		t.Errorf("both builds on one phone must share its device key")
	}
	if other.DeviceKey == prod.DeviceKey {
		t.Errorf("two phones must never share a device key")
	}
}

func TestTheDevicePlayingIsTheOutputAndOthersAreRemotes(t *testing.T) {
	p := connectParty(t)
	phone := play(t, p, "phone0001", "prod")
	if !phone.IsHost || phone.IsRemote() {
		t.Fatalf("the device playing must be the output")
	}
	p.Playback.SetTrack(&phone.MemberId, &Track{VideoId: "song"}, 0, true, nil, nil)

	laptop := join(t, p, "laptop001", "prod")
	if !laptop.IsRemote() || laptop.IsHost {
		t.Fatalf("a device opening while another plays must be a remote")
	}
	if p.ClockMember() != phone {
		t.Errorf("the playing device must stay the clock")
	}
}

func TestAnIdleDeviceIsNeverHandedTheMusic(t *testing.T) {
	// A tablet left open at home signs in first after a server restart.
	p := connectParty(t)
	tablet := join(t, p, "tablet001", "prod")
	if tablet.IsHost || !tablet.IsRemote() || p.OutputDevice != "" {
		t.Fatalf("a device that is not playing must not become the output")
	}
	phone := play(t, p, "phone0001", "prod")
	if !phone.IsHost || !tablet.IsRemote() {
		t.Fatalf("the phone with music coming out of it must be the output")
	}
}

func TestAPausedOutputIsKept(t *testing.T) {
	p := connectParty(t)
	phone := play(t, p, "phone0001", "prod")
	p.Playback.SetTrack(&phone.MemberId, &Track{VideoId: "song"}, 0, false, nil, nil)
	// Paused for a long time: still nobody else's to take.
	p.Playback.UpdatedAtMs = clock.NowMs() - 60*60*1000
	laptop := join(t, p, "laptop001", "prod")
	if !laptop.IsRemote() || laptop.IsHost || !phone.IsHost {
		t.Fatalf("a paused output must not be taken over")
	}
}

func TestAnOutputThatDroppedOffKeepsItsPlace(t *testing.T) {
	p := connectParty(t)
	phone := play(t, p, "phone0001", "prod")
	p.Playback.SetTrack(&phone.MemberId, &Track{VideoId: "song"}, 0, true, nil, nil)
	phone.Connected = false

	// The tablet at home reconnects while the phone is in a tunnel.
	tablet := join(t, p, "tablet001", "prod")
	if !tablet.IsRemote() || tablet.IsHost {
		t.Fatalf("a device must not be handed the music because the output dropped off")
	}
	// The phone is back, whatever it says about playing: it is still the output.
	back := join(t, p, "phone0001", "prod")
	if back != phone || !phone.IsHost || phone.IsRemote() || !tablet.IsRemote() {
		t.Fatalf("the output must come back as the output")
	}
}

func TestTheLastDeviceLeavingStopsTheParty(t *testing.T) {
	p := connectParty(t)
	phone := play(t, p, "phone0001", "prod")
	p.Playback.SetTrack(&phone.MemberId, &Track{VideoId: "song"}, 0, true, nil, nil)
	p.Remove(phone.MemberId)
	if p.Playback.IsPlaying {
		t.Fatalf("an account party with nobody playing it must not keep running")
	}
	back := join(t, p, "phone0001", "prod")
	if !back.IsHost || p.Playback.Track == nil || p.Playback.Track.VideoId != "song" {
		t.Errorf("the output coming back must pick the session up where it stopped")
	}
}

func TestTransferMovesTheOutputAndLeavesRoomToLoad(t *testing.T) {
	p := connectParty(t)
	phone := play(t, p, "phone0001", "prod")
	p.Playback.SetTrack(&phone.MemberId, &Track{VideoId: "song"}, 0, true, nil, nil)
	p.Playback.PositionMs = 30_000
	p.Playback.AnchorMs = clock.NowMs() - 10_000
	laptop := join(t, p, "laptop001", "prod")
	seq := p.Playback.Seq

	if err := p.Transfer(laptop.MemberId); err != nil {
		t.Fatalf("transfer refused: %v", err)
	}
	if !laptop.IsHost || laptop.IsRemote() || !phone.IsRemote() || phone.IsHost {
		t.Fatalf("transfer must swap who plays")
	}
	if p.ClockMember() != laptop {
		t.Errorf("the new output must be the clock")
	}
	if p.Playback.Seq != seq+1 {
		t.Errorf("transfer must bump seq so devices act on it")
	}
	now := clock.NowMs()
	if got := p.Playback.PositionAt(now); got < 39_900 || got > 40_100 {
		t.Errorf("transfer must carry on from where the party was (~40000), got %d", got)
	}
	if p.Playback.AnchorMs < now+config.TransferLeadMs-50 {
		t.Errorf("transfer must restart a moment ahead for the new device to load")
	}

	phone.Connected = false
	if err := p.Transfer(phone.MemberId); err == nil {
		t.Errorf("playback must not be moved to a device that is not connected")
	}
}

func TestTransferIsOnlyForConnect(t *testing.T) {
	p := NewParty("JAM001")
	host, _ := p.Join("u1", "d1", "Host", nil, "")
	other, _ := p.Join("u2", "d2", "Other", nil, "")
	other.Connected = true
	if err := p.Transfer(other.MemberId); err == nil {
		t.Fatalf("a jam has no single output to move")
	}
	if !host.IsHost {
		t.Errorf("a refused transfer must change nothing")
	}
}

func TestLosingTheOutputMovesNothing(t *testing.T) {
	p := connectParty(t)
	phone := play(t, p, "phone0001", "prod")
	p.Playback.SetTrack(&phone.MemberId, &Track{VideoId: "song"}, 0, true, nil, nil)
	laptop := join(t, p, "laptop001", "prod")

	p.Remove(phone.MemberId)
	if laptop.IsHost || !laptop.IsRemote() {
		t.Fatalf("playback must not move to another device on its own")
	}
	if p.Playback.IsPlaying {
		t.Errorf("the party stops where the output did")
	}
	if p.OutputDevice != "phone0001:prod" {
		t.Errorf("the output's place is kept for when it is back")
	}
}

func TestPressingPlayOnARemoteClaimsTheMusic(t *testing.T) {
	p := connectParty(t)
	phone := play(t, p, "phone0001", "prod")
	laptop := join(t, p, "laptop001", "prod")
	if err := p.Transfer(laptop.MemberId); err != nil {
		t.Fatalf("a device must be able to claim playback for itself: %v", err)
	}
	if !laptop.IsHost || !phone.IsRemote() || p.OutputDevice != "laptop001:prod" {
		t.Fatalf("the claiming device must become the output")
	}
}

func TestConnectPartiesOutliveTheirDevices(t *testing.T) {
	p := connectParty(t)
	now := clock.NowMs()
	p.CreatedAtMs = now - config.PartyMaxAgeMs - 1
	p.EmptySinceMs = nil
	if p.IsExpired(now) {
		t.Errorf("an account's party has no maximum age")
	}
	empty := now - config.EmptyPartyTTLMs - 1
	p.EmptySinceMs = &empty
	if p.IsExpired(now) {
		t.Errorf("an account's party must outlive a jam's empty timeout")
	}
	long := now - config.ConnectIdleTTLMs - 1
	p.EmptySinceMs = &long
	if !p.IsExpired(now) {
		t.Errorf("an account's party must eventually be swept")
	}
}

func TestConnectLimitsDevicesNotRoles(t *testing.T) {
	p := connectParty(t)
	for i := 0; i < config.ConnectMaxDevices; i++ {
		join(t, p, "device"+string(rune('a'+i))+"xxxx", "prod")
	}
	if _, err := p.JoinConnect("gw:tino", "onetoomany", "prod", "X", "Tino", nil); err == nil {
		t.Fatalf("an account must be limited to ConnectMaxDevices")
	}
	if _, err := p.JoinConnect("gw:tino", "devicea"+"xxxx", "prod", "X", "Tino", nil); err != nil {
		t.Errorf("a device already in must always be able to come back: %v", err)
	}
	_ = protocol.RoleRemote
}

func TestAWokenDeviceTakesOverEvenWhileAnotherPlays(t *testing.T) {
	p := connectParty(t)
	phone := play(t, p, "phone0001", "prod")
	p.Playback.SetTrack(&phone.MemberId, &Track{VideoId: "song"}, 0, true, nil, nil)
	if err := p.ExpectOutput("laptop001:prod"); err != nil {
		t.Fatalf("expect refused: %v", err)
	}

	// A different device arriving meanwhile is still a remote.
	tablet := join(t, p, "tablet001", "prod")
	if !tablet.IsRemote() {
		t.Fatalf("only the woken device is handed playback")
	}

	laptop := join(t, p, "laptop001", "prod")
	if laptop.IsRemote() || !laptop.IsHost || !phone.IsRemote() {
		t.Fatalf("the woken device must take playback over on arrival")
	}
	if !p.Playback.IsPlaying || p.Playback.AnchorMs <= clock.NowMs() {
		t.Errorf("playback must carry on, restarted a moment ahead for the new device")
	}
	if p.PendingOutput != "" {
		t.Errorf("the wake must be used up")
	}

	// Coming back a second time is an ordinary arrival.
	join(t, p, "phone0001", "prod")
	if p.ClockMember() != laptop {
		t.Errorf("a used-up wake must not hand playback over again")
	}
}

func TestAnExpiredWakeIsIgnored(t *testing.T) {
	p := connectParty(t)
	phone := join(t, p, "phone0001", "prod")
	p.Playback.SetTrack(&phone.MemberId, &Track{VideoId: "song"}, 0, true, nil, nil)
	_ = p.ExpectOutput("laptop001:prod")
	p.PendingUntilMs = clock.NowMs() - 1
	if laptop := join(t, p, "laptop001", "prod"); !laptop.IsRemote() {
		t.Fatalf("a wake that came too late must not hijack playback")
	}
}

func TestAPlayingDeviceComingBackReclaimsAnIdleParty(t *testing.T) {
	// A redeploy wiped the party; the idle phone happened to sign in first.
	p := connectParty(t)
	phone := join(t, p, "phone0001", "prod")
	tablet, err := p.JoinConnect("gw:tino", "tablet001", "prod", "Tablet", "Tino", nil, true)
	if err != nil {
		t.Fatal(err)
	}
	tablet.Connected = true
	if tablet.IsRemote() || !tablet.IsHost || !phone.IsRemote() {
		t.Fatalf("the device with music coming out of it must come back as the output")
	}
}

func TestAPlayingDeviceDoesNotStealAPartyThatIsPlaying(t *testing.T) {
	p := connectParty(t)
	phone := play(t, p, "phone0001", "prod")
	p.Playback.SetTrack(&phone.MemberId, &Track{VideoId: "song"}, 0, true, nil, nil)
	tablet, _ := p.JoinConnect("gw:tino", "tablet001", "prod", "Tablet", "Tino", nil, true)
	if !tablet.IsRemote() {
		t.Fatalf("a party already playing elsewhere keeps its output")
	}
}

func TestConnectHoldsAWholePlaylist(t *testing.T) {
	p := connectParty(t)
	phone := join(t, p, "phone0001", "prod")
	album := make([]*Track, 120)
	for i := range album {
		album[i] = &Track{VideoId: fmt.Sprintf("t%d", i), FromContext: true}
	}
	p.Playback.SetQueue(&phone.MemberId, album, 0)
	if len(p.Playback.Queue) != 120 {
		t.Fatalf("a 120-track album must survive in Connect, got %d", len(p.Playback.Queue))
	}
	jam := NewParty("JAM002")
	jam.Playback.SetQueue(nil, album, 0)
	if len(jam.Playback.Queue) != 1+config.MaxUpcomingQueue {
		t.Errorf("a jam keeps its own limit, got %d", len(jam.Playback.Queue))
	}
	if !p.Playback.Queue[5].FromContext {
		t.Errorf("a track's section must survive the queue")
	}
}

func TestTheClockFillsInAMissingDuration(t *testing.T) {
	p := connectParty(t)
	phone := play(t, p, "phone0001", "prod")
	laptop := join(t, p, "laptop001", "prod")
	p.Playback.SetTrack(&laptop.MemberId, &Track{VideoId: "song"}, 0, true, nil, nil)
	seq := p.Playback.Seq
	if p.LearnDuration(laptop, "song", 200_000) {
		t.Fatalf("only the device playing knows the length")
	}
	if !p.LearnDuration(phone, "song", 200_000) || *p.Playback.Track.DurationMs != 200_000 || p.Playback.Seq != seq+1 {
		t.Fatalf("the clock's length must be taken and broadcast")
	}
	if p.LearnDuration(phone, "song", 199_000) {
		t.Errorf("a known length is not overwritten")
	}
}

func TestTrackFromWireKeepsItsSection(t *testing.T) {
	tr := TrackFromWire(map[string]interface{}{"videoId": "a", "fromContext": true})
	if tr == nil || !tr.FromContext {
		t.Fatalf("fromContext must come through")
	}
}

func TestVolumeIsTheOutputsToShare(t *testing.T) {
	p := connectParty(t)
	phone := play(t, p, "phone0001", "prod")
	laptop := join(t, p, "laptop001", "prod")
	p.Playback.SetTrack(&phone.MemberId, &Track{VideoId: "song"}, 0, true, nil, nil)

	if err := p.SetVolume(laptop, 0.5); err == nil {
		t.Fatalf("a remote must not set a volume the output has not offered")
	}
	if err := p.VolumeState(laptop, 0.5, true, 15); err == nil {
		t.Fatalf("only the output says what its volume is")
	}
	if err := p.VolumeState(phone, 0.4, true, 15); err != nil {
		t.Fatal(err)
	}
	if err := p.SetVolume(laptop, 0.8); err != nil || *p.VolumeTarget != 0.8 || p.VolumeReqSeq != 1 {
		t.Fatalf("an offered volume must be requestable from a remote: %v", err)
	}
	// The output's report of where it is must not overwrite the request.
	_ = p.VolumeState(phone, 0.4, true, 15)
	if *p.VolumeTarget != 0.8 || *p.Volume != 0.4 || p.VolumeReqSeq != 1 {
		t.Fatalf("a report is not a request: target %v volume %v seq %d", *p.VolumeTarget, *p.Volume, p.VolumeReqSeq)
	}
	if err := p.SetVolume(laptop, 1.5); err == nil {
		t.Errorf("out-of-range volume must be refused")
	}
	if wire := p.PlaybackToWire(clock.NowMs()); wire["volumeControl"] != true || wire["volumeSteps"] != 15 {
		t.Errorf("the volume must travel on the state: %v", wire)
	}

	_ = p.VolumeState(phone, 0.4, false, 15)
	if err := p.SetVolume(laptop, 0.9); err == nil {
		t.Fatalf("an output that switched it off must refuse other devices")
	}
	if err := p.SetVolume(phone, 0.9); err != nil {
		t.Errorf("the output can always set its own: %v", err)
	}

	_ = p.VolumeState(phone, 0.4, true, 15)
	_ = p.Transfer(laptop.MemberId)
	if p.Volume != nil || p.VolumeControl || p.VolumeTarget != nil {
		t.Errorf("a new output's volume is unknown until it says")
	}
	if p.VolumeReqSeq == 0 {
		t.Errorf("the request count must carry on across a transfer")
	}
}

func TestADeviceArrivingWithMusicPlayingKeepsIt(t *testing.T) {
	// A phone already playing in a car signs in while the tablet at home is the
	// paused output.
	p := connectParty(t)
	tablet := play(t, p, "tablet001", "prod")
	p.Playback.SetTrack(&tablet.MemberId, &Track{VideoId: "old"}, 0, false, nil, nil)
	phone := play(t, p, "phone0001", "prod")
	if !phone.IsHost || phone.IsRemote() || !tablet.IsRemote() || p.ClockMember() != phone {
		t.Fatalf("music already playing must not be stopped for a paused output")
	}
	if p.Playback.UpdatedBy == nil || *p.Playback.UpdatedBy != phone.MemberId {
		t.Errorf("the phone must not be handed the tablet's song")
	}
	// The tablet reconnecting, idle, changes nothing.
	if back := join(t, p, "tablet001", "prod"); !back.IsRemote() || !phone.IsHost {
		t.Fatalf("an idle device must not take the music back")
	}
}

func TestAnOutputThatPlayedOnWhileAwayKeepsItsSong(t *testing.T) {
	p := connectParty(t)
	phone := play(t, p, "phone0001", "prod")
	tablet := join(t, p, "tablet001", "prod")
	p.Playback.SetTrack(&tablet.MemberId, &Track{VideoId: "old"}, 0, false, nil, nil)
	back := play(t, p, "phone0001", "prod")
	if !back.IsHost || p.Playback.UpdatedBy == nil || *p.Playback.UpdatedBy != phone.MemberId {
		t.Fatalf("an output still playing must not be handed the paused song")
	}
}

func TestAPlayingOutputIsNotTakenByAnArrival(t *testing.T) {
	p := connectParty(t)
	phone := play(t, p, "phone0001", "prod")
	p.Playback.SetTrack(&phone.MemberId, &Track{VideoId: "song"}, 0, true, nil, nil)
	if tablet := play(t, p, "tablet001", "prod"); !tablet.IsRemote() || !phone.IsHost {
		t.Fatalf("an output that is playing keeps the music")
	}
}
