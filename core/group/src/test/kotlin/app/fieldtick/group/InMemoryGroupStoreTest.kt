package app.fieldtick.group

class InMemoryGroupStoreTest : GroupStoreContract() {
    override fun newStore(): GroupStore = InMemoryGroupStore()
}
