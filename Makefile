# InterNyet Makefile
# Quick build, test, and multi-device ADB install workflow

APP_ID_PLAY := xin.ctkqiang.internyet
APP_ID_FOSS := xin.ctkqiang.internyet.foss
MAIN_ACTIVITY := xin.ctkqiang.internyet.MainActivity

APK_PLAY_DEBUG := app/build/outputs/apk/play/debug/app-play-debug.apk
APK_FOSS_DEBUG := app/build/outputs/apk/foss/debug/app-foss-debug.apk

ADB ?= adb
DEVICE ?=
ADB_TARGET := $(if $(DEVICE),-s $(DEVICE),)

# Auto-select JDK 21 / Android Studio JBR when available on macOS
GRADLE_JAVA_HOME ?= $(shell \
  if [ -x "/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home/bin/java" ]; then \
    echo "/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home"; \
  elif [ -x "/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/java" ]; then \
    echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home"; \
  else \
    echo "$$JAVA_HOME"; \
  fi)

GRADLE := JAVA_HOME="$(GRADLE_JAVA_HOME)" ./gradlew

.PHONY: help test build build-play build-foss release release-foss \
        install install-play install-foss install-all install-all-foss \
        run run-foss devices logs uninstall clean

help:
	@echo "InterNyet — Offline Zero-Trace Walkie-Talkie"
	@echo ""
	@echo "Targets:"
	@echo "  make test              Run unit tests (Play + FOSS)"
	@echo "  make build             Build Play debug APK (Hotspot UDP + Nearby)"
	@echo "  make build-foss        Build FOSS debug APK (Hotspot UDP only, zero GMS)"
	@echo "  make release           Build Play release APK"
	@echo "  make release-foss      Build FOSS release APK"
	@echo "  make install           Build & install Play APK (optional: DEVICE=<serial>)"
	@echo "  make install-foss      Build & install FOSS APK (optional: DEVICE=<serial>)"
	@echo "  make install-all       Build & install Play APK to ALL connected phones"
	@echo "  make install-all-foss  Build & install FOSS APK to ALL connected phones"
	@echo "  make run               Install & launch Play APK"
	@echo "  make run-foss          Install & launch FOSS APK"
	@echo "  make devices           List connected ADB devices"
	@echo "  make logs              Tail logcat for InterNyet"
	@echo "  make uninstall         Uninstall Play & FOSS packages"
	@echo "  make clean             Clean Gradle build outputs"

test:
	$(GRADLE) testPlayDebugUnitTest testFossDebugUnitTest

build: build-play

build-play:
	$(GRADLE) assemblePlayDebug

build-foss:
	$(GRADLE) assembleFossDebug

release:
	$(GRADLE) assemblePlayRelease

release-foss:
	$(GRADLE) assembleFossRelease

install: install-play

install-play: build-play
	$(ADB) $(ADB_TARGET) install -r $(APK_PLAY_DEBUG)

install-foss: build-foss
	$(ADB) $(ADB_TARGET) install -r $(APK_FOSS_DEBUG)

install-all: build-play
	@serials=$$($(ADB) devices | awk 'NR>1 && $$2=="device" {print $$1}'); \
	if [ -z "$$serials" ]; then \
		echo "No ADB devices connected. Run 'make devices' to check."; \
		exit 1; \
	fi; \
	for s in $$serials; do \
		echo "Installing $(APK_PLAY_DEBUG) -> $$s"; \
		$(ADB) -s $$s install -r $(APK_PLAY_DEBUG); \
	done

install-all-foss: build-foss
	@serials=$$($(ADB) devices | awk 'NR>1 && $$2=="device" {print $$1}'); \
	if [ -z "$$serials" ]; then \
		echo "No ADB devices connected. Run 'make devices' to check."; \
		exit 1; \
	fi; \
	for s in $$serials; do \
		echo "Installing $(APK_FOSS_DEBUG) -> $$s"; \
		$(ADB) -s $$s install -r $(APK_FOSS_DEBUG); \
	done

run: install-play
	$(ADB) $(ADB_TARGET) shell am start -n $(APP_ID_PLAY)/$(MAIN_ACTIVITY)

run-foss: install-foss
	$(ADB) $(ADB_TARGET) shell am start -n $(APP_ID_FOSS)/$(MAIN_ACTIVITY)

devices:
	$(ADB) devices -l

logs:
	$(ADB) $(ADB_TARGET) logcat -v time | grep -iE "internyet|Nearby|AudioRecord|AudioTrack"

uninstall:
	-$(ADB) $(ADB_TARGET) uninstall $(APP_ID_PLAY)
	-$(ADB) $(ADB_TARGET) uninstall $(APP_ID_FOSS)

clean:
	$(GRADLE) clean
