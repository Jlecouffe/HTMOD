/*
 * HTMod Linux : connexion RFCOMM par socket du noyau (AF_BLUETOOTH / BTPROTO_RFCOMM), en
 * non-bloquant avec délai, comme le pont Windows sonde ses canaux. L'appairage Bluetooth
 * classique se fait avec l'outil du bureau (bluetoothctl, GNOME...), comme sous Windows.
 */
package main

import (
	"fmt"
	"time"

	"golang.org/x/sys/unix"
)

func rfcommDial(mac string, channel uint8, timeout time.Duration) (int, error) {
	addr, err := parseMac(mac)
	if err != nil {
		return -1, err
	}
	fd, err := unix.Socket(unix.AF_BLUETOOTH, unix.SOCK_STREAM|unix.SOCK_CLOEXEC, unix.BTPROTO_RFCOMM)
	if err != nil {
		return -1, fmt.Errorf("socket RFCOMM : %v", err)
	}
	if err := unix.SetNonblock(fd, true); err != nil {
		unix.Close(fd)
		return -1, err
	}
	sa := &unix.SockaddrRFCOMM{Addr: addr, Channel: channel}
	err = unix.Connect(fd, sa)
	if err == unix.EINPROGRESS || err == unix.EAGAIN {
		// Connexion en cours : on attend qu'elle aboutisse, au plus `timeout`.
		deadline := time.Now().Add(timeout)
		for {
			left := time.Until(deadline)
			if left <= 0 {
				unix.Close(fd)
				return -1, fmt.Errorf("canal %d : délai dépassé", channel)
			}
			fds := []unix.PollFd{{Fd: int32(fd), Events: unix.POLLOUT}}
			n, perr := unix.Poll(fds, int(left/time.Millisecond)+1)
			if perr == unix.EINTR {
				continue
			}
			if perr != nil {
				unix.Close(fd)
				return -1, perr
			}
			if n == 0 {
				unix.Close(fd)
				return -1, fmt.Errorf("canal %d : délai dépassé", channel)
			}
			soErr, gerr := unix.GetsockoptInt(fd, unix.SOL_SOCKET, unix.SO_ERROR)
			if gerr != nil {
				unix.Close(fd)
				return -1, gerr
			}
			if soErr != 0 {
				unix.Close(fd)
				return -1, fmt.Errorf("canal %d : %v", channel, unix.Errno(soErr))
			}
			break
		}
	} else if err != nil {
		unix.Close(fd)
		return -1, fmt.Errorf("canal %d : %v", channel, err)
	}
	if err := unix.SetNonblock(fd, false); err != nil {
		unix.Close(fd)
		return -1, err
	}
	return fd, nil
}
