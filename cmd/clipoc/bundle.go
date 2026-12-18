package main

import (
	"archive/zip"
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path"
	"path/filepath"
)

// The bundle format is pocing's (video/bundle.go): a zip holding
// manifest.json plus the raw capture files it names, so
// `pocing video --bundle F` replays what clipoc captured.

type stepSpec struct {
	Name         string `json:"name"`
	RequestPath  string `json:"request"`
	ResponsePath string `json:"response"`
	DelayMs      int    `json:"delay_ms"`
	NR           string `json:"nr"`
	NS           string `json:"ns"`
	ScrollR      int    `json:"scroll_r"`
	ScrollS      int    `json:"scroll_s"`
}

type bundleStep struct {
	spec     stepSpec
	req, res []byte
}

func readBundle(p string) ([]bundleStep, error) {
	zr, err := zip.OpenReader(p)
	if err != nil {
		return nil, err
	}
	defer zr.Close()
	files := map[string]*zip.File{}
	for _, f := range zr.File {
		files[path.Clean(f.Name)] = f
	}
	read := func(name string) ([]byte, error) {
		f, ok := files[path.Clean(name)]
		if !ok {
			return nil, fmt.Errorf("%s is missing %q", p, name)
		}
		rc, err := f.Open()
		if err != nil {
			return nil, err
		}
		defer rc.Close()
		return io.ReadAll(rc)
	}
	mb, err := read("manifest.json")
	if err != nil {
		return nil, err
	}
	var mf struct {
		Steps []stepSpec `json:"steps"`
	}
	if err := json.Unmarshal(mb, &mf); err != nil {
		return nil, fmt.Errorf("%s manifest: %w", p, err)
	}
	steps := make([]bundleStep, len(mf.Steps))
	for i, s := range mf.Steps {
		if steps[i].req, err = read(s.RequestPath); err != nil {
			return nil, err
		}
		if steps[i].res, err = read(s.ResponsePath); err != nil {
			return nil, err
		}
		steps[i].spec = s
	}
	return steps, nil
}

func appendBundle(p, name string, req, res []byte, delayMs int) (int, error) {
	var steps []bundleStep
	if _, err := os.Stat(p); err == nil {
		if steps, err = readBundle(p); err != nil {
			return 0, err
		}
	}
	steps = append(steps, bundleStep{spec: stepSpec{Name: name, DelayMs: delayMs}, req: req, res: res})

	var buf bytes.Buffer
	zw := zip.NewWriter(&buf)
	specs := make([]stepSpec, len(steps))
	for i, s := range steps {
		spec := s.spec
		spec.RequestPath = fmt.Sprintf("%02d-request.http", i+1)
		spec.ResponsePath = fmt.Sprintf("%02d-response.http", i+1)
		specs[i] = spec
		for _, f := range []struct {
			n string
			b []byte
		}{{spec.RequestPath, s.req}, {spec.ResponsePath, s.res}} {
			w, err := zw.Create(f.n)
			if err != nil {
				return 0, err
			}
			if _, err := w.Write(f.b); err != nil {
				return 0, err
			}
		}
	}
	mb, err := json.MarshalIndent(map[string]any{"steps": specs}, "", "  ")
	if err != nil {
		return 0, err
	}
	w, err := zw.Create("manifest.json")
	if err != nil {
		return 0, err
	}
	if _, err := w.Write(mb); err != nil {
		return 0, err
	}
	if err := zw.Close(); err != nil {
		return 0, err
	}
	// Write beside the target and rename, so a failure never truncates a good bundle.
	if dir := filepath.Dir(p); dir != "" {
		if err := os.MkdirAll(dir, 0o755); err != nil {
			return 0, err
		}
	}
	tmp, err := os.CreateTemp(filepath.Dir(p), ".clipoc-*.zip")
	if err != nil {
		return 0, err
	}
	if _, err := tmp.Write(buf.Bytes()); err != nil {
		tmp.Close()
		os.Remove(tmp.Name())
		return 0, err
	}
	if err := tmp.Close(); err != nil {
		os.Remove(tmp.Name())
		return 0, err
	}
	return len(steps), os.Rename(tmp.Name(), p)
}
