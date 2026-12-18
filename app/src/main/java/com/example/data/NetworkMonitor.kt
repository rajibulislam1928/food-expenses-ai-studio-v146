package com.example.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface NetworkConnectivityProvider {
  val isOnline: StateFlow<Boolean>
  fun isOnlineNow(): Boolean
  fun unregister() = Unit
}

class MutableNetworkConnectivityProvider(initialOnline: Boolean = true) :
  NetworkConnectivityProvider {
  private val _isOnline = MutableStateFlow(initialOnline)
  override val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

  override fun isOnlineNow(): Boolean = _isOnline.value

  fun setOnline(online: Boolean) {
    _isOnline.value = online
  }
}

class AndroidNetworkConnectivityProvider(context: Context) : NetworkConnectivityProvider {
  private val cm =
    context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE)
      as? ConnectivityManager

  private val _isOnline = MutableStateFlow(queryOnlineNow())
  override val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

  private val networkCallback =
    object : ConnectivityManager.NetworkCallback() {
      override fun onAvailable(network: Network) {
        _isOnline.value = queryOnlineNow()
      }

      override fun onLost(network: Network) {
        _isOnline.value = queryOnlineNow()
      }

      override fun onCapabilitiesChanged(
        network: Network,
        networkCapabilities: NetworkCapabilities,
      ) {
        _isOnline.value = queryOnlineNow()
      }
    }

  init {
    runCatching {
      val request =
        NetworkRequest.Builder()
          .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
          .build()
      cm?.registerNetworkCallback(request, networkCallback)
    }
  }

  override fun isOnlineNow(): Boolean {
    val online = queryOnlineNow()
    _isOnline.value = online
    return online
  }

  override fun unregister() {
    runCatching { cm?.unregisterNetworkCallback(networkCallback) }
  }

  private fun queryOnlineNow(): Boolean {
    val manager = cm ?: return true
    return runCatching {
      val active = manager.activeNetwork ?: return@runCatching false
      val caps = manager.getNetworkCapabilities(active) ?: return@runCatching false
      caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ||
          caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
          caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
          caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
          caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
    }.getOrDefault(false)
  }
}
