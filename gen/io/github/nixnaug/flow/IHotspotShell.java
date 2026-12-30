/*
 * This file is auto-generated.  DO NOT MODIFY.
 *
 * DO NOT CHECK THIS FILE INTO A CODE TREE (e.g. git, etc..).
 * ALWAYS GENERATE THIS FILE FROM UPDATED AIDL COMPILER
 * AS A BUILD INTERMEDIATE ONLY. THIS IS NOT SOURCE CODE.
 */
package io.github.nixnaug.flow;
/** 以 shell 身份运行的一端，由自带的热点助手或 Shizuku 启动，见 HotspotShell。 */
public interface IHotspotShell extends android.os.IInterface
{
  /** Default implementation for IHotspotShell. */
  public static class Default implements io.github.nixnaug.flow.IHotspotShell
  {
    /** Shizuku 用固定编号通知旧版本退出。 */
    @Override public void destroy() throws android.os.RemoteException
    {
    }
    /**
     * 准备好热点的出口网络，返回它的 TUN。current 是 App 手里还开着的网络名：
     * 仍然有效时接着用它，返回 null。
     */
    @Override public android.os.ParcelFileDescriptor open(java.lang.String current, android.os.IBinder client) throws android.os.RemoteException
    {
      return null;
    }
    /** 出口网络的网卡名。 */
    @Override public java.lang.String name() throws android.os.RemoteException
    {
      return null;
    }
    /** 热点现在实际走的网卡，没有就是空串。 */
    @Override public java.lang.String upstream() throws android.os.RemoteException
    {
      return null;
    }
    /** 重启这些类型的共享，让系统重新选出口。返回空串表示成功。 */
    @Override public java.lang.String restart(int[] types) throws android.os.RemoteException
    {
      return null;
    }
    /** 打开这种共享。返回空串表示成功。 */
    @Override public java.lang.String start(int type) throws android.os.RemoteException
    {
      return null;
    }
    /** 只关掉这些类型的共享。 */
    @Override public void stop(int[] types) throws android.os.RemoteException
    {
    }
    /** 关掉这些类型的共享，然后撤掉出口网络。 */
    @Override public void close(int[] types) throws android.os.RemoteException
    {
    }
    /** App 更新后，用新的安装包重新启动自己。只用于自带的热点助手。 */
    @Override public void relaunch() throws android.os.RemoteException
    {
    }
    @Override
    public android.os.IBinder asBinder() {
      return null;
    }
  }
  /** Local-side IPC implementation stub class. */
  public static abstract class Stub extends android.os.Binder implements io.github.nixnaug.flow.IHotspotShell
  {
    /** Construct the stub and attach it to the interface. */
    @SuppressWarnings("this-escape")
    public Stub()
    {
      this.attachInterface(this, DESCRIPTOR);
    }
    /**
     * Cast an IBinder object into an io.github.nixnaug.flow.IHotspotShell interface,
     * generating a proxy if needed.
     */
    public static io.github.nixnaug.flow.IHotspotShell asInterface(android.os.IBinder obj)
    {
      if ((obj==null)) {
        return null;
      }
      android.os.IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
      if (((iin!=null)&&(iin instanceof io.github.nixnaug.flow.IHotspotShell))) {
        return ((io.github.nixnaug.flow.IHotspotShell)iin);
      }
      return new io.github.nixnaug.flow.IHotspotShell.Stub.Proxy(obj);
    }
    @Override public android.os.IBinder asBinder()
    {
      return this;
    }
    @Override public boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply, int flags) throws android.os.RemoteException
    {
      java.lang.String descriptor = DESCRIPTOR;
      if (code >= android.os.IBinder.FIRST_CALL_TRANSACTION && code <= android.os.IBinder.LAST_CALL_TRANSACTION) {
        data.enforceInterface(descriptor);
      }
      if (code == INTERFACE_TRANSACTION) {
        reply.writeString(descriptor);
        return true;
      }
      switch (code)
      {
        case TRANSACTION_destroy:
        {
          this.destroy();
          reply.writeNoException();
          break;
        }
        case TRANSACTION_open:
        {
          java.lang.String _arg0;
          _arg0 = data.readString();
          android.os.IBinder _arg1;
          _arg1 = data.readStrongBinder();
          android.os.ParcelFileDescriptor _result = this.open(_arg0, _arg1);
          reply.writeNoException();
          _Parcel.writeTypedObject(reply, _result, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
          break;
        }
        case TRANSACTION_name:
        {
          java.lang.String _result = this.name();
          reply.writeNoException();
          reply.writeString(_result);
          break;
        }
        case TRANSACTION_upstream:
        {
          java.lang.String _result = this.upstream();
          reply.writeNoException();
          reply.writeString(_result);
          break;
        }
        case TRANSACTION_restart:
        {
          int[] _arg0;
          _arg0 = data.createIntArray();
          java.lang.String _result = this.restart(_arg0);
          reply.writeNoException();
          reply.writeString(_result);
          break;
        }
        case TRANSACTION_start:
        {
          int _arg0;
          _arg0 = data.readInt();
          java.lang.String _result = this.start(_arg0);
          reply.writeNoException();
          reply.writeString(_result);
          break;
        }
        case TRANSACTION_stop:
        {
          int[] _arg0;
          _arg0 = data.createIntArray();
          this.stop(_arg0);
          reply.writeNoException();
          break;
        }
        case TRANSACTION_close:
        {
          int[] _arg0;
          _arg0 = data.createIntArray();
          this.close(_arg0);
          reply.writeNoException();
          break;
        }
        case TRANSACTION_relaunch:
        {
          this.relaunch();
          reply.writeNoException();
          break;
        }
        default:
        {
          return super.onTransact(code, data, reply, flags);
        }
      }
      return true;
    }
    private static class Proxy implements io.github.nixnaug.flow.IHotspotShell
    {
      private android.os.IBinder mRemote;
      Proxy(android.os.IBinder remote)
      {
        mRemote = remote;
      }
      @Override public android.os.IBinder asBinder()
      {
        return mRemote;
      }
      public java.lang.String getInterfaceDescriptor()
      {
        return DESCRIPTOR;
      }
      /** Shizuku 用固定编号通知旧版本退出。 */
      @Override public void destroy() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_destroy, _data, _reply, 0);
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
      /**
       * 准备好热点的出口网络，返回它的 TUN。current 是 App 手里还开着的网络名：
       * 仍然有效时接着用它，返回 null。
       */
      @Override public android.os.ParcelFileDescriptor open(java.lang.String current, android.os.IBinder client) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        android.os.ParcelFileDescriptor _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeString(current);
          _data.writeStrongBinder(client);
          boolean _status = mRemote.transact(Stub.TRANSACTION_open, _data, _reply, 0);
          _reply.readException();
          _result = _Parcel.readTypedObject(_reply, android.os.ParcelFileDescriptor.CREATOR);
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      /** 出口网络的网卡名。 */
      @Override public java.lang.String name() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        java.lang.String _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_name, _data, _reply, 0);
          _reply.readException();
          _result = _reply.readString();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      /** 热点现在实际走的网卡，没有就是空串。 */
      @Override public java.lang.String upstream() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        java.lang.String _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_upstream, _data, _reply, 0);
          _reply.readException();
          _result = _reply.readString();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      /** 重启这些类型的共享，让系统重新选出口。返回空串表示成功。 */
      @Override public java.lang.String restart(int[] types) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        java.lang.String _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeIntArray(types);
          boolean _status = mRemote.transact(Stub.TRANSACTION_restart, _data, _reply, 0);
          _reply.readException();
          _result = _reply.readString();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      /** 打开这种共享。返回空串表示成功。 */
      @Override public java.lang.String start(int type) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        java.lang.String _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(type);
          boolean _status = mRemote.transact(Stub.TRANSACTION_start, _data, _reply, 0);
          _reply.readException();
          _result = _reply.readString();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      /** 只关掉这些类型的共享。 */
      @Override public void stop(int[] types) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeIntArray(types);
          boolean _status = mRemote.transact(Stub.TRANSACTION_stop, _data, _reply, 0);
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
      /** 关掉这些类型的共享，然后撤掉出口网络。 */
      @Override public void close(int[] types) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeIntArray(types);
          boolean _status = mRemote.transact(Stub.TRANSACTION_close, _data, _reply, 0);
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
      /** App 更新后，用新的安装包重新启动自己。只用于自带的热点助手。 */
      @Override public void relaunch() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_relaunch, _data, _reply, 0);
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
    }
    static final int TRANSACTION_destroy = (android.os.IBinder.FIRST_CALL_TRANSACTION + 16777114);
    static final int TRANSACTION_open = (android.os.IBinder.FIRST_CALL_TRANSACTION + 1);
    static final int TRANSACTION_name = (android.os.IBinder.FIRST_CALL_TRANSACTION + 2);
    static final int TRANSACTION_upstream = (android.os.IBinder.FIRST_CALL_TRANSACTION + 3);
    static final int TRANSACTION_restart = (android.os.IBinder.FIRST_CALL_TRANSACTION + 4);
    static final int TRANSACTION_start = (android.os.IBinder.FIRST_CALL_TRANSACTION + 7);
    static final int TRANSACTION_stop = (android.os.IBinder.FIRST_CALL_TRANSACTION + 6);
    static final int TRANSACTION_close = (android.os.IBinder.FIRST_CALL_TRANSACTION + 5);
    static final int TRANSACTION_relaunch = (android.os.IBinder.FIRST_CALL_TRANSACTION + 8);
  }
  /** @hide */
  public static final java.lang.String DESCRIPTOR = "io.github.nixnaug.flow.IHotspotShell";
  /** Shizuku 用固定编号通知旧版本退出。 */
  public void destroy() throws android.os.RemoteException;
  /**
   * 准备好热点的出口网络，返回它的 TUN。current 是 App 手里还开着的网络名：
   * 仍然有效时接着用它，返回 null。
   */
  public android.os.ParcelFileDescriptor open(java.lang.String current, android.os.IBinder client) throws android.os.RemoteException;
  /** 出口网络的网卡名。 */
  public java.lang.String name() throws android.os.RemoteException;
  /** 热点现在实际走的网卡，没有就是空串。 */
  public java.lang.String upstream() throws android.os.RemoteException;
  /** 重启这些类型的共享，让系统重新选出口。返回空串表示成功。 */
  public java.lang.String restart(int[] types) throws android.os.RemoteException;
  /** 打开这种共享。返回空串表示成功。 */
  public java.lang.String start(int type) throws android.os.RemoteException;
  /** 只关掉这些类型的共享。 */
  public void stop(int[] types) throws android.os.RemoteException;
  /** 关掉这些类型的共享，然后撤掉出口网络。 */
  public void close(int[] types) throws android.os.RemoteException;
  /** App 更新后，用新的安装包重新启动自己。只用于自带的热点助手。 */
  public void relaunch() throws android.os.RemoteException;
  /** @hide */
  static class _Parcel {
    static private <T> T readTypedObject(
        android.os.Parcel parcel,
        android.os.Parcelable.Creator<T> c) {
      if (parcel.readInt() != 0) {
          return c.createFromParcel(parcel);
      } else {
          return null;
      }
    }
    static private <T extends android.os.Parcelable> void writeTypedObject(
        android.os.Parcel parcel, T value, int parcelableFlags) {
      if (value != null) {
        parcel.writeInt(1);
        value.writeToParcel(parcel, parcelableFlags);
      } else {
        parcel.writeInt(0);
      }
    }
  }
}
