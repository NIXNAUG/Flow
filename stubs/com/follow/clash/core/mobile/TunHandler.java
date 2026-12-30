package com.follow.clash.core.mobile;
public interface TunHandler {
  boolean protect(int fd) throws Exception;
  int resolveUid(int protocol, String source, String target) throws Exception;
  String resolvePackage(int uid) throws Exception;
}
