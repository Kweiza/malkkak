package app.malgyeol.core.common

/**
 * 사람이 시킨 것을 저장하는 길. DB 와 설정이 함께 쓴다.
 *
 * 저장공간이 꽉 차 적지 못해도 앱은 그대로 돈다. 한 번 더 해 볼 수 있어야 하므로 [launch] 와 [run] 에 주는 일은
 * 도중에 멈춰도 처음부터 다시 할 수 있어야 한다.
 */
interface Edits {
    /** 시키고 잊는다. 적지 못하면 앱이 알린다. */
    fun launch(edit: suspend () -> Unit)

    /** 끝날 때까지 기다린다. 기다리던 화면이 먼저 닫혀도 끝까지 적는다. 적지 못했으면 앱이 알리고 null. */
    suspend fun <T : Any> run(edit: suspend () -> T): T?

    /**
     * 시킨 사람이 없는 일. 적지 못하면 null 을 돌려줄 뿐 알리지 않는다. 다음에 저절로 다시 하거나, 못 해도 잃을 것이 없는 일에만 쓴다.
     *
     * 잡아 둔 자리([SpareSpace])도 내놓지 않는다. 그 자리는 사람이 휴지통을 비우거나 하던 것을 멈출 때 쓴다.
     */
    suspend fun <T : Any> quietly(edit: suspend () -> T): T?
}
